"""Container-only IDE bridge. Never runs learner code on the application host."""
import ast
import base64
import contextlib
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import threading
import time

ROOT = Path('/workspace')
COURSE = Path('/opt/devsim/course')
LIMIT = 200_000
OUTPUT_LIMIT = 32_768


class RequestError(Exception):
    def __init__(self, code, message, details=None):
        self.code, self.details = code, details or {}
        super().__init__(message)


def contract():
    return json.loads((COURSE / 'workspace.json').read_text(encoding='utf-8'))


def source_file(path, writable=False):
    files = {item['path']: item for item in contract()['files']}
    if path not in files:
        raise RequestError('WORKSPACE_FILE_NOT_FOUND', 'Unknown course file')
    entry = files[path]
    if writable and entry['role'] != 'starter':
        raise RequestError('WORKSPACE_READ_ONLY', 'Acceptance files are read-only')
    return entry, (ROOT if entry['role'] == 'starter' else COURSE / 'tests')


@contextlib.contextmanager
def parent_fd(root, path):
    # Traverse using directory descriptors: symlinks and replacement races cannot escape root.
    parts = path.split('/')
    if any(not part or part in ('.', '..') for part in parts):
        raise RequestError('WORKSPACE_PATH_UNSAFE', 'Invalid file path')
    fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for part in parts[:-1]:
            child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd, parts[-1]
    finally:
        os.close(fd)


def read_bytes(path, root):
    with parent_fd(root, path) as (fd, name):
        handle = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
        with os.fdopen(handle, 'rb') as stream:
            import stat
            if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
                raise RequestError('WORKSPACE_PATH_UNSAFE', 'Only regular files are supported')
            data = stream.read(LIMIT + 1)
    if len(data) > LIMIT:
        raise RequestError('WORKSPACE_FILE_TOO_LARGE', 'File exceeds 200 KB')
    return data


def view(path):
    entry, root = source_file(path)
    data = read_bytes(path, root)
    return {'path': path, 'content': data.decode('utf-8'), 'role': entry['role'],
            'readOnly': entry['role'] != 'starter', 'revision': hashlib.sha256(data).hexdigest()}


def synchronize(changes):
    if not isinstance(changes, list) or not changes or len(changes) > 50:
        raise RequestError('WORKSPACE_SYNC_INVALID', 'Require 1–50 changes')
    staged, seen = [], set()
    try:
        for change in changes:
            path = change['path']
            _, root = source_file(path, writable=True)
            if path in seen:
                raise RequestError('WORKSPACE_SYNC_INVALID', 'Duplicate path')
            seen.add(path)
            current = view(path)
            if current['revision'] != change.get('baseRevision'):
                raise RequestError('WORKSPACE_REVISION_CONFLICT', 'File changed; reload and merge',
                                   {'path': path, 'currentRevision': current['revision']})
            data = change['content'].encode('utf-8')
            if len(data) > LIMIT:
                raise RequestError('WORKSPACE_FILE_TOO_LARGE', 'File exceeds 200 KB')
            with parent_fd(root, path) as (fd, name):
                temporary = '.devsim-' + os.urandom(16).hex()
                handle = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=fd)
                with os.fdopen(handle, 'wb') as stream:
                    stream.write(data)
                    stream.flush()
                    os.fsync(stream.fileno())
                staged.append((os.dup(fd), temporary, name))
        for fd, temporary, name in staged:
            os.replace(temporary, name, src_dir_fd=fd, dst_dir_fd=fd)
        return {'files': [view(change['path']) for change in changes]}
    finally:
        for fd, temporary, _ in staged:
            with contextlib.suppress(FileNotFoundError):
                os.unlink(temporary, dir_fd=fd)
            os.close(fd)


def execute(argv, seconds=10):
    started = time.monotonic()
    process = subprocess.Popen(argv, cwd=ROOT, stdin=subprocess.DEVNULL,
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True,
                               env={'PATH': '/usr/local/bin:/usr/bin:/bin', 'HOME': '/tmp',
                                    'PYTHONDONTWRITEBYTECODE': '1', 'PYTHONIOENCODING': 'utf-8'})
    captured = [bytearray(), bytearray()]
    truncated = [False]

    def drain(stream, output):
        while chunk := stream.read(4096):
            remaining = OUTPUT_LIMIT - len(output)
            output.extend(chunk[:remaining])
            if len(chunk) > remaining:
                truncated[0] = True

    threads = [threading.Thread(target=drain, args=(stream, output), daemon=True)
               for stream, output in zip((process.stdout, process.stderr), captured)]
    for thread in threads:
        thread.start()
    timed_out = False
    try:
        process.wait(timeout=seconds)
    except subprocess.TimeoutExpired:
        timed_out = True
    finally:
        # Also reap descendants that outlive the entrypoint or inherit output pipes.
        with contextlib.suppress(ProcessLookupError):
            os.killpg(process.pid, signal.SIGKILL)
        process.wait()
        for thread in threads:
            thread.join(timeout=2)
        process.stdout.close()
        process.stderr.close()
    return {'status': 'TIMEOUT' if timed_out else ('PASSED' if process.returncode == 0 else 'FAILED'),
            'exitCode': process.returncode, 'stdout': captured[0].decode('utf-8', errors='replace'),
            'stderr': captured[1].decode('utf-8', errors='replace'), 'truncated': truncated[0],
            'durationMs': round((time.monotonic() - started) * 1000)}


UNIT_RUNNER = r'''
import contextlib, importlib.util, io, json, sys, unittest
sys.path.insert(0, '/workspace')
cases = []
class Result(unittest.TestResult):
    def addSuccess(self, test):
        super().addSuccess(test); cases.append({'id': test.id(), 'status': 'PASSED'})
    def addFailure(self, test, err):
        super().addFailure(test, err); cases.append({'id': test.id(), 'status': 'FAILED', 'message': self._exc_info_to_string(err, test)[-4000:]})
    def addError(self, test, err):
        super().addError(test, err); cases.append({'id': test.id(), 'status': 'ERROR', 'message': self._exc_info_to_string(err, test)[-4000:]})
    def addSkip(self, test, reason):
        super().addSkip(test, reason); cases.append({'id': test.id(), 'status': 'SKIPPED', 'message': reason})
    def addExpectedFailure(self, test, err):
        super().addExpectedFailure(test, err); cases.append({'id': test.id(), 'status': 'EXPECTED_FAILURE'})
    def addUnexpectedSuccess(self, test):
        super().addUnexpectedSuccess(test); cases.append({'id': test.id(), 'status': 'UNEXPECTED_SUCCESS'})
    def addSubTest(self, test, subtest, err):
        super().addSubTest(test, subtest, err)
        if err: cases.append({'id': str(subtest), 'status': 'FAILED', 'message': self._exc_info_to_string(err, test)[-4000:]})
suite = unittest.TestSuite()
for index, path in enumerate(json.loads(sys.argv[1])):
    spec = importlib.util.spec_from_file_location('_devsim_test_' + str(index), path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    suite.addTests(unittest.defaultTestLoader.loadTestsFromModule(module))
result = Result(); suite.run(result)
print('\nDEVSIM_TEST_RESULT=' + json.dumps({'testsRun': result.testsRun, 'cases': cases}))
sys.exit(0 if result.testsRun > 0 and result.wasSuccessful() and not result.skipped and not result.expectedFailures else 1)
'''


def run_tests():
    tests = [str(COURSE / 'tests' / item['path']) for item in contract()['files'] if item['role'] == 'test' and item['path'].endswith('.py')]
    if not tests:
        raise RequestError('PYTHON_TESTS_MISSING', 'No Python acceptance tests configured')
    result = execute(['python3', '-I', '-B', '-c', UNIT_RUNNER, json.dumps(tests)])
    output, marker, report = result['stdout'].rpartition('\nDEVSIM_TEST_RESULT=')
    if marker and not result['truncated']:
        try:
            document = json.loads(report)
            if set(document) != {'testsRun', 'cases'} or type(document['testsRun']) is not int or not isinstance(document['cases'], list):
                raise ValueError('Invalid test report')
            result['testsRun'] = document['testsRun']
            result['cases'] = document['cases']
            result['stdout'] = output
            if result['status'] == 'PASSED' and (document['testsRun'] < 1 or not document['cases']
                    or any(case.get('status') != 'PASSED' for case in document['cases'])):
                result['status'] = 'FAILED'
        except (ValueError, TypeError, KeyError, AttributeError):
            result['status'] = 'ERROR'
    elif result['status'] == 'PASSED':
        result['status'] = 'ERROR'
    return result


def check_ast():
    results = []
    for rule in contract().get('astRules', []):
        source_file(rule['path'], writable=True)
        try:
            tree = ast.parse(read_bytes(rule['path'], ROOT).decode('utf-8'), filename=rule['path'])
            def matches(node):
                if type(node).__name__ != rule['node']:
                    return False
                name = getattr(node, 'name', None)
                if isinstance(node, ast.Call):
                    name = getattr(node.func, 'id', getattr(node.func, 'attr', None))
                return not rule.get('name') or name == rule['name']
            count = sum(matches(node) for node in ast.walk(tree))
            results.append({**rule, 'actual': count, 'passed': count >= rule['minimum']})
        except SyntaxError as error:
            results.append({**rule, 'passed': False, 'line': error.lineno, 'message': error.msg})
    return {'status': 'PASSED' if results and all(item['passed'] for item in results) else 'FAILED', 'rules': results}


def language(request):
    path = request['path']
    item, _ = source_file(path)
    source = request.get('content', view(path)['content'])
    if len(source.encode('utf-8')) > LIMIT:
        raise RequestError('WORKSPACE_FILE_TOO_LARGE', 'Source exceeds 200 KB')
    diagnostics = []
    try:
        ast.parse(source, filename=path)
    except SyntaxError as error:
        diagnostics.append({'line': error.lineno, 'column': error.offset, 'severity': 'error', 'message': error.msg})
    operation = request.get('operation', 'diagnostics')
    if operation == 'diagnostics':
        return {'diagnostics': diagnostics}
    try:
        import jedi
    except ImportError:
        raise RequestError('PYTHON_LANGUAGE_UNAVAILABLE', 'Build the Python sandbox image with Jedi installed')
    script = jedi.Script(source, path=str(ROOT / path), project=jedi.Project(str(ROOT), smart_sys_path=False))
    line, column = request.get('line', 1), request.get('column', 0)
    if operation == 'completion':
        return {'items': [{'label': value.name, 'kind': value.type, 'insertText': value.complete} for value in script.complete(line, column)[:100]], 'diagnostics': diagnostics}
    if operation not in ('hover', 'definition'):
        raise RequestError('PYTHON_LANGUAGE_INVALID', 'Unknown language operation')
    values = script.infer(line, column) if operation == 'hover' else script.goto(line, column, follow_imports=True)
    return {'items': [{'name': value.name, 'description': value.description, 'line': value.line,
                       'column': value.column, 'path': str(value.module_path.relative_to(ROOT)) if value.module_path and value.module_path.is_relative_to(ROOT) else None,
                       'documentation': value.docstring()[:4000]} for value in values[:20]], 'diagnostics': diagnostics}


def dispatch(request):
    operation = request.get('operation')
    if operation == 'files':
        return {'files': [view(item['path']) for item in contract()['files']]}
    if operation == 'sync':
        return synchronize(request.get('files'))
    if operation == 'run':
        path = request.get('path', 'main.py')
        source_file(path, writable=True)
        read_bytes(path, ROOT)
        return execute(['python3', '-B', '-I', '-c', "import runpy,sys; sys.path.insert(0,'/workspace'); runpy.run_path(sys.argv[1],run_name='__main__')", str(ROOT / path)])
    if operation == 'unit':
        return run_tests()
    if operation == 'ast':
        return check_ast()
    if operation == 'acceptance':
        checks = contract()['checks']
        before = {item['path']: view(item['path'])['revision'] for item in contract()['files'] if item['role'] == 'starter'}
        results = {kind: dispatch({'operation': kind}) for kind in ('unit', 'stdout', 'ast') if checks.get(kind)}
        after = {item['path']: view(item['path'])['revision'] for item in contract()['files'] if item['role'] == 'starter'}
        if before != after:
            return {'status': 'ERROR', 'code': 'WORKSPACE_CHANGED_DURING_ACCEPTANCE', 'revisions': after}
        statuses = {value['status'] for value in results.values()}
        status = 'TIMEOUT' if 'TIMEOUT' in statuses else 'ERROR' if 'ERROR' in statuses else 'PASSED' if results and statuses == {'PASSED'} else 'FAILED'
        return {'status': status, 'checks': results, 'revisions': before}
    if operation == 'stdout':
        result = dispatch({'operation': 'run', 'path': contract().get('entrypoint', 'main.py')})
        result['expected'] = contract().get('expectedStdout')
        if result['status'] == 'PASSED' and (result['truncated'] or result['stdout'] != result['expected']):
            result['status'] = 'FAILED'
        return result
    if operation == 'language':
        return language(request['request'])
    if operation == 'debug':
        import debug_agent
        return debug_agent.dispatch(request['request'])
    raise RequestError('WORKSPACE_OPERATION_INVALID', 'Unknown operation')


def main():
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    sys.modules['workspace_agent'] = sys.modules[__name__]
    try:
        request = json.loads(base64.b64decode(''.join(sys.argv[1:]), validate=True))
        with open('/tmp/devsim-workspace.lock', 'a') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            result = dispatch(request)
        print(json.dumps({'data': result}, ensure_ascii=False))
    except RequestError as error:
        print(json.dumps({'error': {'code': error.code, 'message': str(error), 'details': error.details}}))
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(json.dumps({'error': {'code': 'WORKSPACE_REQUEST_FAILED', 'message': type(error).__name__}}))


if __name__ == '__main__':
    main()
