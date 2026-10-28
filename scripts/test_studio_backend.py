#!/usr/bin/env python3
"""Run the backend suite and require the Studio Docker/PostgreSQL tests to actually execute."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
REQUIRED = (
    'com.example.devsim.migration.FlywayMigrationEpic0Test',
    'com.example.devsim.studio.application.PythonWorkspaceIntegrationTest',
    'com.example.devsim.studio.infrastructure.StudioDraftStoreIntegrationTest',
    'com.example.devsim.verification.infrastructure.VerificationJobStoreIntegrationTest',
)


def main():
    try:
        docker_host = subprocess.check_output(['docker', 'context', 'inspect', '--format', '{{.Endpoints.docker.Host}}'], text=True, timeout=15).strip()
        subprocess.run(['docker', 'image', 'inspect', 'simulator/python:1'], stdout=subprocess.DEVNULL, check=True, timeout=15)
        env = os.environ.copy()
        env.update(DOCKER_HOST=docker_host, DEVSIM_PYTHON_INTEGRATION='true')
        maven = shutil.which('mvn')
        if not maven:
            raise RuntimeError('Maven is not on PATH')
        reports = ROOT / 'runtime/target/surefire-reports'
        for name in REQUIRED:
            (reports / ('TEST-' + name + '.xml')).unlink(missing_ok=True)
        status = subprocess.run([maven, '-Dapi.version=1.44', 'test'], cwd=ROOT / 'runtime', env=env).returncode
        if status:
            return status
        for name in REQUIRED:
            suite = ET.parse(reports / ('TEST-' + name + '.xml')).getroot()
            if int(suite.get('tests', '0')) < 1 or any(int(suite.get(key, '0')) for key in ('skipped', 'failures', 'errors')):
                raise RuntimeError('Required tests did not pass without skips: ' + name)
            print('Required integration gate passed: ' + name)
        return 0
    except (OSError, RuntimeError, subprocess.SubprocessError, ET.ParseError) as error:
        print('Studio verification failed: ' + str(error), file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
