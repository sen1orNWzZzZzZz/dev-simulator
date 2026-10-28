"""Real bdb execution with an instance-local Unix socket; no debug port is published."""
import base64
import bdb
import contextlib
import json
import os
from pathlib import Path
import socket
import signal
import subprocess
import sys
import threading
import time
import uuid

SOCKET = '/tmp/devsim-debug/control.sock'
MAX_MESSAGE = 256_000


class Output:
    def __init__(self):
        self.value = ''
        self.truncated = False
    def write(self, value):
        remaining = 32_768 - len(self.value)
        self.value += value[:remaining]
        self.truncated |= len(value) > remaining
        return len(value)
    def flush(self):
        pass


def display(value, depth=0):
    # Never invoke learner-defined __repr__ while inspecting variables.
    kind = type(value)
    if kind in (str, int, float, bool, bytes, type(None)):
        return repr(value)[:200]
    if depth < 2 and kind in (list, tuple):
        return '[' + ', '.join(display(item, depth + 1) for item in value[:20]) + ']'
    if depth < 2 and kind is dict:
        import itertools
        return '{' + ', '.join(display(key, depth + 1) + ': ' + display(item, depth + 1)
                               for key, item in itertools.islice(value.items(), 20)) + '}'
    return '<' + kind.__name__[:100] + '>'


class Debugger(bdb.Bdb):
    def __init__(self, request):
        super().__init__()
        self.session = request['sessionId']
        self.condition = threading.Condition()
        self.output = Output()
        self.command = None
        self.stop_id = 0
        self.state = {'sessionId': self.session, 'status': 'RUNNING', 'stopId': 0, 'stack': []}
        self.path = '/workspace/' + request['path']
        self.breakpoints(request.get('breakpoints', []))

    def breakpoints(self, points):
        from workspace_agent import source_file, read_bytes, ROOT, RequestError
        if len(points) > 100:
            raise RequestError('DEBUG_BREAKPOINT_INVALID', 'At most 100 breakpoints')
        validated = []
        for point in points:
            source_file(point['path'], writable=True)
            lines = read_bytes(point['path'], ROOT).decode('utf-8').splitlines()
            if type(point['line']) is not int or point['line'] < 1 or point['line'] > len(lines):
                raise RequestError('DEBUG_BREAKPOINT_INVALID', 'Breakpoint outside file')
            validated.append(('/workspace/' + point['path'], point['line']))
        self.clear_all_breaks()
        for path, line in validated:
            error = self.set_break(path, line)
            if error:
                raise RequestError('DEBUG_BREAKPOINT_INVALID', error)

    def snapshot(self):
        with self.condition:
            return {**self.state, 'stdout': self.output.value, 'truncated': self.output.truncated}

    def stopped(self, frame, reason):
        stack = []
        cursor = frame
        while cursor and len(stack) < 8:
            filename = cursor.f_code.co_filename
            if filename.startswith('/workspace/'):
                stack.append({'id': len(stack), 'path': filename[len('/workspace/'):],
                              'line': cursor.f_lineno, 'function': cursor.f_code.co_name,
                              'variables': [{'name': key[:80] if type(key) is str else '<key>', 'type': type(value).__name__[:80], 'value': display(value)[:200]}
                                            for key, value in list(cursor.f_locals.items())[:20]]})
            cursor = cursor.f_back
        if not stack:
            return
        with self.condition:
            self.stop_id += 1
            self.state = {'sessionId': self.session, 'status': 'PAUSED', 'stopId': self.stop_id,
                          'reason': reason, 'stack': stack}
            self.condition.notify_all()
            while self.command is None:
                self.condition.wait()
            command, self.command = self.command, None
            self.state = {**self.state, 'status': 'RUNNING', 'stack': []}
        if command == 'continue':
            self.set_continue()
        elif command == 'next':
            self.set_next(frame)
        elif command == 'step':
            self.set_step()
        elif command == 'return':
            self.set_return(frame)
        elif command == 'stop':
            self.set_quit()

    def user_line(self, frame):
        self.stopped(frame, 'breakpoint' if self.break_here(frame) else 'step')

    def user_return(self, frame, value):
        self.stopped(frame, 'return')

    def user_exception(self, frame, exc_info):
        self.stopped(frame, 'exception:' + exc_info[0].__name__)

    def run_program(self):
        try:
            from workspace_agent import read_bytes, ROOT
            source = read_bytes(self.path[len('/workspace/'):], ROOT).decode('utf-8')
            code = compile(source, self.path, 'exec')
            sys.path.insert(0, '/workspace')
            with contextlib.redirect_stdout(self.output), contextlib.redirect_stderr(self.output):
                self.run(code, {'__name__': '__main__', '__file__': self.path})
            status = 'TERMINATED'
        except BaseException as error:
            status = 'ERROR'
            self.output.write(type(error).__name__ + '\n')
        with self.condition:
            self.state = {**self.state, 'status': status, 'stack': []}
            self.condition.notify_all()

    def control(self, request):
        from workspace_agent import RequestError
        if request.get('action') == 'probe':
            return self.snapshot()
        if request.get('sessionId') != self.session:
            raise RequestError('DEBUG_SESSION_NOT_FOUND', 'Debug session not found')
        action = request.get('action', 'state')
        with self.condition:
            if action == 'breakpoints':
                if self.state['status'] != 'PAUSED':
                    raise RequestError('DEBUG_STATE_CONFLICT', 'Pause before changing breakpoints')
                self.breakpoints(request.get('breakpoints', []))
            elif action == 'pause':
                self.set_step()
            elif action in ('continue', 'next', 'step', 'return', 'stop'):
                if action != 'stop' and (self.state['status'] != 'PAUSED' or request.get('stopId') != self.stop_id):
                    raise RequestError('DEBUG_STATE_CONFLICT', 'Control requires the current paused stopId')
                if action == 'stop' and self.state['status'] != 'PAUSED':
                    return {**self.snapshot(), 'status': 'TERMINATED', '_exit': True}
                previous = self.stop_id
                self.command = action
                self.condition.notify_all()
                self.condition.wait_for(lambda: self.stop_id != previous or self.state['status'] in ('TERMINATED', 'ERROR'), timeout=1)
            elif action != 'state':
                raise RequestError('DEBUG_ACTION_INVALID', 'Unknown debug action')
        return self.snapshot()


def call(request):
    with socket.socket(socket.AF_UNIX) as client:
        client.settimeout(4)
        client.connect(SOCKET)
        client.sendall(json.dumps(request).encode() + b'\n')
        with client.makefile('rb') as stream:
            return json.loads(stream.readline(MAX_MESSAGE + 1))


def dispatch(request):
    from workspace_agent import source_file, view, RequestError
    action = request.get('action', 'state')
    if action == 'start':
        source_file(request['path'], writable=True)
        if request.get('revision') != view(request['path'])['revision']:
            raise RequestError('WORKSPACE_REVISION_CONFLICT', 'Save and reload before debugging')
        if os.path.exists(SOCKET):
            try:
                previous = call({'action': 'probe'})
                if previous.get('data', {}).get('status') not in ('TERMINATED', 'ERROR'):
                    raise RequestError('DEBUG_SESSION_ACTIVE', 'Stop the existing debug session first')
            except (OSError, ValueError):
                pass
            else:
                call({'action': 'stop', 'sessionId': previous['data']['sessionId']})
        request['sessionId'] = str(uuid.uuid4())
        directory = Path(SOCKET).parent
        directory.mkdir(mode=0o700, exist_ok=True)
        if directory.is_symlink() or directory.stat().st_uid != os.getuid():
            raise RequestError('DEBUG_PATH_UNSAFE', 'Invalid debug socket directory')
        with contextlib.suppress(FileNotFoundError):
            os.unlink(SOCKET)
        process = subprocess.Popen(['python3', '-I', str(Path(__file__).resolve()), base64.b64encode(json.dumps(request).encode()).decode()],
                                   stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                   start_new_session=True)
        for _ in range(60):
            if process.poll() is not None:
                raise RequestError('DEBUG_START_FAILED', 'Debugger failed to start; check breakpoints and syntax')
            try:
                result = call({'action': 'state', 'sessionId': request['sessionId']})
                break
            except OSError:
                time.sleep(0.025)
        else:
            process.kill()
            raise RequestError('DEBUG_START_FAILED', 'Debugger did not start')
    else:
        try:
            result = call(request)
        except (OSError, ValueError):
            raise RequestError('DEBUG_SESSION_NOT_FOUND', 'Debug session ended or sandbox restarted')
    if 'error' in result:
        error = result['error']
        raise RequestError(error['code'], error['message'])
    return result['data']


def serve(request):
    from workspace_agent import RequestError
    debugger = Debugger(request)
    with socket.socket(socket.AF_UNIX) as server:
        server.bind(SOCKET)
        os.chmod(SOCKET, 0o600)
        server.listen(4)
        threading.Thread(target=lambda: (time.sleep(900), os.killpg(os.getpgrp(), signal.SIGKILL)), daemon=True).start()
        threading.Thread(target=debugger.run_program, daemon=True).start()
        while True:
            with server.accept()[0] as client:
                client.settimeout(4)
                try:
                    with client.makefile('rb') as stream:
                        command = json.loads(stream.readline(MAX_MESSAGE + 1))
                    result = debugger.control(command)
                    should_exit = result.pop('_exit', False)
                    client.sendall(json.dumps({'data': result}).encode() + b'\n')
                    if should_exit or command.get('action') == 'stop':
                        os.killpg(os.getpgrp(), signal.SIGKILL)
                except RequestError as error:
                    client.sendall(json.dumps({'error': {'code': error.code, 'message': str(error)}}).encode() + b'\n')
                except (ValueError, OSError, KeyError, TypeError):
                    with contextlib.suppress(OSError):
                        client.sendall(b'{"error":{"code":"DEBUG_REQUEST_INVALID","message":"Invalid debug request"}}\n')


if __name__ == '__main__':
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    serve(json.loads(base64.b64decode(sys.argv[1])))
