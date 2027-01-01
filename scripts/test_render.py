import json
from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]


class RenderInstall(unittest.TestCase):
    def test_installs_every_migration_in_numeric_order_before_grants(self):
        sql = json.loads(subprocess.check_output(
            [sys.executable, ROOT / 'deploy/render/bootstrap.py', '--json'], text=True))
        self.assertIn('CREATE ROLE sahara_app LOGIN', sql[0])
        migrations = ROOT / 'src/main/resources/db/migration'
        files = sorted(migrations.glob('V*.sql'), key=lambda f: int(f.name.split('__')[0][1:]))
        for i, path in enumerate(files, 2):
            self.assertIn(path.read_text(encoding='utf-8').strip(), sql[i])
        self.assertIn('GRANT USAGE ON SCHEMA public TO sahara_app', sql[len(files) + 2])
        self.assertIn('ALTER ROLE sahara_app PASSWORD', sql[-2])
        self.assertIn('current_setting', sql[-1])
