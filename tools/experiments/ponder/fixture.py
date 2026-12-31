"""Build disposable v5 data for annotation QA. Original examples and the served pack stay intact."""
import argparse
import json
import os
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]


def build(out):
    project = out/'fixture'
    base = project/'blueprints'
    base.mkdir(exist_ok=False, parents=True)
    press = base/'press'
    shutil.copytree(ROOT/'examples/tutorial/blueprints/press', press)
    opts = press/'gear_lesson.ui.json'
    data = json.loads(opts.read_text('utf8'))
    # Request existing component and pivot tables on the disposable compilation only.
    data.update(component_selection=True, menu_viewports=[dict(id="lesson", locator=True)])
    opts.write_text(json.dumps(data, ensure_ascii=False, indent=2), 'utf8')
    car = base/'wayfarers'
    car.mkdir()
    for name in ['trail_rover.bbmodel', 'trail_rover.ui.json']:
        shutil.copy2(ROOT/'blueprints/wayfarers'/name, car/name)
    cli = [Path(os.environ['JAVA_HOME'])/'bin/java', '-jar', ROOT/'cli/build/libs/ModelCore-CLI.jar']
    target = ['--target', '26.3', '--output', out/'data']
    for mode in ('build', 'check'):
        extra = ['--project', project, '--profile', 'mixed', '--cache', out/'cache', '--jobs', '2'] if mode == 'build' else []
        subprocess.run([*cli, mode, *target, *extra], check=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('out', type=Path)
    build(parser.parse_args().out.resolve())
