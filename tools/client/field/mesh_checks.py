"""Generate the 26.3 loopback UV, depth and two-part movement comparison after mesh_fixture.py."""
import argparse
import json
from pathlib import Path

from matrix import field
from pair import Side


def script(measure=False):
    s = Side('A')
    s.wait(25)
    s.command('gamemode creative')
    s.wait()
    s.add('tp', [0, -60, 3, 180, 15])
    s.add('time', 'noon')
    s.command('weather clear')
    s.wait(20)
    renderers = ['native', 'ray', 'mesh']
    if not measure:
        s.command('mcore render compatibility')
        s.wait()
        s.open('machine menu')
        s.record('machine-compat')
        s.click(53)
        s.command('mcore render quality')
        s.wait()
        s.open('mcore render menu probe_ray_both')
        s.record('front')
        for i in range(8):
            s.click(46)
            s.record('turn-' + str(i + 1))
        s.click(53)
    s.add('hide_hud')
    s.wait(20)
    s.record('empty-view')
    if measure:
        for i in range(3):
            field(s.steps, 'probe_native_both', 'native', 0, 'still', 'origin', 200, f'empty-r{i}')
            for r in renderers[i:] + renderers[:i]:
                field(s.steps, f'probe_{r}_both', r, 1, 'hinge', 'origin', 200,
                      f'probe_{r}_both-{r}-1-hinge-origin-r{i}')
    else:
        for r in renderers:
            for motion in ('still', 'hinge'):
                s.command(f'fieldprobe start probe_{r}_both {r} 1 {motion} origin')
                s.add('wait_displays', 1 if motion == 'still' else 2)
                s.wait(10)
                s.record(r + '-' + motion)
                if motion == 'hinge':
                    s.wait(15)
                    s.record(r + '-turn')
                    s.command('fieldprobe surface dark')
                    s.wait(24)
                    s.record(r + '-dark')
                    s.command('fieldprobe surface arm')
                    s.wait(20)
                    s.record(r + '-back')
                s.command('fieldprobe clear')
                s.add('wait_displays', 0)
                s.wait()
    s.add('hide_hud', False)
    return dict(steps=s.steps, stop_on_error=True)


if __name__ == '__main__':
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument('output', type=Path)
    args.add_argument('--measure', action='store_true')
    cfg = args.parse_args()
    cfg.output.write_text(json.dumps(script(cfg.measure), indent=1), 'utf8')
