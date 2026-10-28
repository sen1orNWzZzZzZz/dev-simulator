#!/usr/bin/env python3
"""Verify cloud draft -> compiled release -> author suite -> publication -> Python IDE APIs.

--self-host uses a disposable PostgreSQL database and a separate application process.
Build simulator/python:1 and run mvn dependency:build-classpath first (see deploy/python-studio.md).
"""
import argparse
import contextlib
import json
import os
from pathlib import Path
import socket
import subprocess
import time
import urllib.error
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]


class Api:
    def __init__(self, base, token=None, tenant=None):
        self.base, self.token, self.tenant = base, token, tenant

    def call(self, method, path, body=None, expected=200):
        headers = {'Content-Type': 'application/json'}
        if self.token:
            headers['Authorization'] = 'Bearer ' + self.token
        if self.tenant:
            headers['X-Tenant-Id'] = self.tenant
        request = urllib.request.Request(self.base + path, None if body is None else json.dumps(body).encode(), headers, method=method)
        try:
            response = urllib.request.urlopen(request, timeout=45)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            document = json.load(response)
            if response.status != expected:
                raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}: {document}')
            return document['data'] if response.status < 400 else document


def docker(*args):
    return subprocess.check_output(['docker', *args], text=True, encoding='utf-8', errors='replace', timeout=60).strip()


def wait_for(probe, seconds=90):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = probe()
        if value:
            return value
        time.sleep(0.5)
    raise TimeoutError('Operation did not reach its expected state')


@contextlib.contextmanager
def server(self_host, report_dir):
    if not self_host:
        yield None
        return
    name = 'devsim-studio-e2e-' + uuid.uuid4().hex[:12]
    process = None
    with (report_dir / 'server.log').open('w', encoding='utf-8') as log:
        try:
            docker('run', '-d', '--name', name, '-e', 'POSTGRES_DB=devsim', '-e', 'POSTGRES_USER=devsim',
                   '-e', 'POSTGRES_PASSWORD=studio-test', '-p', '127.0.0.1::5432', 'postgres:16-alpine')
            database_port = docker('port', name, '5432/tcp').split(':')[-1]
            with socket.socket() as port_probe:
                port_probe.bind(('127.0.0.1', 0))
                port = port_probe.getsockname()[1]
            env = os.environ.copy()
            env.update(DEVSIM_DB_URL=f'jdbc:postgresql://localhost:{database_port}/devsim', DEVSIM_DB_USER='devsim',
                       DEVSIM_DB_PASSWORD='studio-test', DEVSIM_PORT=str(port), DEVSIM_SEED_USERS='true',
                       DEVSIM_ARTIFACT_STORE_DIR=str(report_dir / 'artifacts'))
            env['DOCKER_HOST'] = docker('context', 'inspect', '--format', '{{.Endpoints.docker.Host}}')
            for role in ('student', 'author', 'reviewer', 'admin', 'instructor'):
                env['DEVSIM_SEED_PASSWORD_' + role.upper()] = role + '123'
            classpath = str(ROOT / 'runtime/target/classes') + os.pathsep + (ROOT / 'runtime/target/studio-classpath.txt').read_text().strip()
            # Java argument files avoid the Windows command-line length limit.
            arguments = report_dir / 'java.args'
            arguments.write_text('-Dapi.version=1.44\n"-Ddevsim.artifact-store.dir=' + str(report_dir / 'artifacts').replace('\\', '/')
                                 + '"\n-cp\n"' + classpath.replace('\\', '/') + '"\ncom.example.devsim.DevsimRuntimeApplication\n', encoding='utf-8')
            process = subprocess.Popen(['java', '@' + str(arguments)], cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT)
            yield f'http://127.0.0.1:{port}'
        finally:
            if process:
                process.terminate()
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=10)
            docker('rm', '-f', name)


def exercise(base, report):
    clients = {}
    instance = None

    def ready():
        try:
            return Api(base).call('GET', '/api/tasks') is not None
        except (urllib.error.URLError, ConnectionError, TimeoutError):
            return False

    def passed(name):
        report['checks'].append(name)
        print('PASS ' + name, flush=True)

    wait_for(ready)
    def seeded():
        try:
            return Api(base).call('POST', '/api/auth/login', {'username': 'admin', 'password': os.environ.get('DEVSIM_SEED_PASSWORD_ADMIN', 'admin123')})
        except AssertionError:
            return None
    wait_for(seeded)
    for role in ('admin', 'author', 'reviewer', 'student'):
        token = Api(base).call('POST', '/api/auth/login', {'username': role, 'password': os.environ.get('DEVSIM_SEED_PASSWORD_' + role.upper(), role + '123')})['token']
        clients[role] = Api(base, token)
    admin, author, reviewer, student = (clients[role] for role in ('admin', 'author', 'reviewer', 'student'))
    tenant = admin.call('POST', '/api/admin/tenants', {'code': 'studio-' + uuid.uuid4().hex[:12], 'name': 'Studio verification', 'type': 'EDUCATION'})['tenantId']
    report['tenantId'] = tenant
    admin.tenant = tenant
    capabilities = admin.call('GET', '/api/tenants/current')['capabilities']
    admin.call('PUT', f'/api/admin/tenants/{tenant}/capabilities', {'capabilities': sorted(set(capabilities) | {'TASK_AUTHORING', 'TASK_REVIEW', 'AUTHOR_TEST_EXECUTION', 'PERSONAL_LAB'})})
    for role, member_type, grant in (('author', 'EXTERNAL', 'TASK_AUTHOR'), ('reviewer', 'EXTERNAL', 'TASK_REVIEWER'), ('student', 'STUDENT', 'LEARNER')):
        admin.call('POST', '/api/tenants/current/members', {'username': role, 'memberType': member_type, 'roleCodes': [grant]})
        clients[role].tenant = tenant
    draft_id = str(uuid.uuid4())
    starter = 'def average(values):\n    return sum(values) / len(values)\n\nprint(average([2, 4]))\n'
    fixed = 'def average(values):\n    if not values:\n        return 0\n    return sum(values) / len(values)\n\nprint(average([2, 4]))\n'
    draft = {'schemaVersion': 'devsim.studio/v1', 'id': draft_id, 'title': 'Python boundary verification',
             'taskKey': 'studio-' + draft_id, 'version': '0.1.0', 'description': 'Handle empty input and prove the result',
             'image': 'simulator/python:1', 'steps': [{'id': 'fix', 'title': 'Fix', 'objective': 'Handle empty input', 'body': 'Run the tests and fix the boundary', 'hint': 'Check the divisor'}],
             'files': [{'path': 'main.py', 'role': 'starter', 'content': starter},
                       {'path': 'test_main.py', 'role': 'test', 'content': 'import unittest\nfrom main import average\nclass Tests(unittest.TestCase):\n    def test_empty(self): self.assertEqual(average([]), 0)\n    def test_normal(self): self.assertEqual(average([2,4]), 3)\n'},
                       {'path': 'reference/main.py', 'role': 'reference', 'content': fixed}],
             'checks': {'unit': True, 'stdout': True, 'ast': True}, 'expectedStdout': '3.0\n',
             'astRules': [{'path': 'main.py', 'node': 'If', 'minimum': 1}], 'updatedAt': '2026-10-28T00:00:00Z'}
    path = '/api/authoring/studio/drafts/' + draft_id
    try:
        snapshot = author.call('PUT', path, {'baseRevision': 0, 'draft': draft})
        assert snapshot['revision'] == 1
        assert author.call('PUT', path, {'baseRevision': 0, 'draft': draft}, 409)['error']['code'] == 'STUDIO_REVISION_CONFLICT'
        Api(base, author.token).call('GET', path, expected=404)
        student.call('GET', path, expected=403)
        author.call('POST', path + ':compile', {'revision': 0}, 409)
        compiled = author.call('POST', path + ':compile', {'revision': 1})
        release = compiled['release']['releaseId']
        report['releaseId'] = release
        assert author.call('POST', path + ':compile', {'revision': 1})['release']['releaseId'] == release
        passed('Cloud revisions, tenant/owner isolation and reproducible compilation')
        assert author.call('POST', f'/api/admin/releases/{release}/submit', expected=409)['error']['code'] == 'AUTHOR_VERIFICATION_REQUIRED'
        job = author.call('POST', f'/api/authoring/releases/{release}/verifications', {'commandId': str(uuid.uuid4())}, 202)['job']['id']

        def complete():
            value = author.call('GET', '/api/authoring/verifications/' + job)
            return value if value['job']['status'] not in ('QUEUED', 'RUNNING') else None

        proof = wait_for(complete, 300)
        report['verification'] = proof
        assert proof['job']['status'] == 'PASSED', proof
        assert len(proof['cases']) == 12 and all(case['cleanupStatus'] == 'CLEANED' and case['status'] == 'PASSED' for case in proof['cases'])
        assert author.call('POST', f'/api/admin/releases/{release}/submit')['status'] == 'TESTED'
        assert reviewer.call('POST', f'/api/admin/releases/{release}/approve')['status'] == 'PUBLISHED'
        passed('12 isolated author cases pass before independent publication review')
        instance = student.call('POST', '/api/task-instances', {'releaseId': release})['instanceId']
        instance_path = '/api/task-instances/' + instance
        wait_for(lambda: student.call('GET', instance_path)['status'] == 'RUNNING')
        workspace = instance_path + '/workspace'
        files = student.call('GET', workspace + '/files')['files']
        main = next(file for file in files if file['path'] == 'main.py')
        test = next(file for file in files if file['path'] == 'test_main.py')
        author.call('GET', workspace + '/files', expected=404)
        assert len(files) == 2 and test['readOnly']
        assert student.call('PUT', workspace + '/files', {'files': [{'path': test['path'], 'baseRevision': test['revision'], 'content': 'pass'}]}, 403)['error']['code'] == 'WORKSPACE_READ_ONLY'
        assert student.call('POST', workspace + '/executions', {'kind': 'unit'})['status'] == 'FAILED'
        # Cross the Linux MAX_ARG_STRLEN boundary and exercise UTF-8 and multi-argument transport.
        large = fixed + '# ' + '注释' * 24000 + '\n'
        saved = student.call('PUT', workspace + '/files', {'files': [{'path': main['path'], 'baseRevision': main['revision'], 'content': large}]})['files'][0]
        assert saved['content'] == large
        student.call('PUT', workspace + '/files', {'files': [{'path': main['path'], 'baseRevision': main['revision'], 'content': 'pass'}]}, 409)
        assert student.call('POST', workspace + '/executions', {'kind': 'unit'})['testsRun'] == 2
        assert student.call('POST', workspace + '/executions', {'kind': 'stdout'})['status'] == 'PASSED'
        assert student.call('POST', workspace + '/executions', {'kind': 'ast'})['status'] == 'PASSED'
        language = student.call('POST', workspace + '/language', {'operation': 'completion', 'path': 'main.py', 'content': 'import math\nmath.sq', 'line': 2, 'column': 7})
        assert any(item['label'] == 'sqrt' for item in language['items'])
        passed('Read-only contracts, large UTF-8 synchronization, real Python tests, stdout, AST and Jedi')
        debug = student.call('POST', workspace + '/debug', {'action': 'start', 'path': 'main.py', 'revision': saved['revision'], 'breakpoints': [{'path': 'main.py', 'line': 4}]})
        session = debug['sessionId']
        debug = wait_for(lambda: (value if (value := student.call('POST', workspace + '/debug', {'action': 'state', 'sessionId': session}))['status'] == 'PAUSED' else None))
        debug = student.call('POST', workspace + '/debug', {'action': 'continue', 'sessionId': session, 'stopId': debug['stopId']})
        assert debug['status'] == 'PAUSED' and debug['stack'][0]['line'] == 4
        assert any(value['name'] == 'values' and value['value'] == '[2, 4]' for value in debug['stack'][0]['variables'])
        student.call('POST', workspace + '/debug', {'action': 'stop', 'sessionId': session})
        passed('Real breakpoint execution exposes the actual frame, locals and call stack')
        outcome = student.call('POST', instance_path + '/steps/fix/checks', {'commandId': str(uuid.uuid4())})
        report['stepOutcome'] = outcome
        assert student.call('GET', instance_path)['status'] == 'COMPLETED'
        passed('Only the normal checker pipeline creates completion evidence')
    finally:
        if instance:
            with contextlib.suppress(Exception):
                student.call('POST', '/api/task-instances/' + instance + '/terminate')
        with contextlib.suppress(Exception):
            author.call('DELETE', path + '?revision=1')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--api', default='http://localhost:18090')
    parser.add_argument('--self-host', action='store_true')
    args = parser.parse_args()
    if not __debug__:
        parser.error('Assertions must be enabled')
    directory = ROOT / 'runtime/target' / ('studio-e2e-' + uuid.uuid4().hex[:12])
    directory.mkdir(parents=True)
    report = {'status': 'FAILED', 'checks': []}
    try:
        with server(args.self_host, directory) as hosted:
            exercise(hosted or args.api, report)
        report['status'] = 'PASSED'
    finally:
        (directory / 'report.json').write_text(json.dumps(report, indent=2), encoding='utf-8')
        print('Report: ' + str(directory / 'report.json'), flush=True)


if __name__ == '__main__':
    main()
