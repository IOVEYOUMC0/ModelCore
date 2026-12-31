"""Generate synchronized scripts for the two managed loopback clients. Output into fresh sibling A/B folders."""
import argparse
import json
from pathlib import Path


class Side:
    def __init__(self, label):
        self.label = label
        self.a = label == 'A'
        self.steps = []

    def add(self, key, value=True):
        self.steps.append({key: value})

    def command(self, text):
        self.add('command', text)

    def wait(self, n=6):
        self.add('wait_ticks', n)

    def barrier(self, name):
        self.add('barrier', name)

    def record(self, name, frames=2):
        self.add('log', name)
        self.add('state')
        self.steps.append({'screenshot': name+'.png', 'frames': frames})

    def ready(self):
        self.wait(30)
        self.command('gamemode creative')
        self.wait(8)
        self.add('tp', [0 if self.a else 2, -60, 4, 180, 5])
        self.add('items')
        self.barrier('loaded')
        self.add('wait_displays', 0)

    def open(self, command):
        self.command(command)
        self.add('wait_screen', 'ContainerScreen')
        self.wait(5)

    def click(self, *slots):
        self.add('batch', [[0, *slots]])
        self.wait(6)

    def menus(self):
        for name, page in [('machine', 'machine menu'), ('press', 'presslesson menu'), ('pot', 'presslesson kitchen')]:
            self.barrier(name+'-start')
            self.add('menu_traffic')
            self.open(page)
            if name == 'machine':
                self.click(45, 47) if self.a else self.click(46)
            elif self.a:
                self.click(47, 51, 49)
            else:
                self.click(52, 48)
            self.barrier(name+'-chosen')
            for i in range(6):
                self.wait(5)
                self.record(name+'-view'+str(i))
            self.barrier(name+'-played')
            if self.a:
                self.click(53)
            self.barrier(name+'-closed-a')
            self.record(name+'-remaining')
            if not self.a:
                self.click(47, 50)
                self.record(name+'-b-zoom')
                self.click(53)
            self.add('menu_traffic', False)
            self.add('items')
            self.barrier(name+'-end')

    def distance(self):
        self.command('gamemode spectator')
        self.wait(10)
        # B owns the field. Crossing the world boundary must not also clear the owner.
        self.add('tp', [0, -60, 4 if self.a else -4, 180 if self.a else 0, 8])
        self.barrier('field')
        if not self.a:
            self.command('fieldprobe start post_fox native 1 still origin')
            self.command('fieldprobe profile test')
        self.add('wait_displays', 10)
        self.add('network')

        def measure(name, position=None, shift=None, cmd=None):
            if position and self.a:
                self.add('tp', position)
            if shift and not self.a:
                self.command('fieldprobe shift '+shift)
            if cmd and self.a:
                self.command(cmd)
                self.add('wait_ms', 3500)
            self.barrier(name+'-ready')
            self.wait(14)
            self.command('fieldprobe status')
            self.record(name)
            self.barrier(name+'-done')

        for n, z in enumerate([4, 9.1, 11.1, 9.1, 7.1]):
            measure('radius-'+str(n), [0,-60,z,180,8])
        measure('above', [0,-53,7.1,180,50])
        measure('back', [0,-60,7.1,180,8])
        measure('stationary', [6,-60,0,90,8])
        # Horizontal movement, then vertical movement. B remains in range for the first three.
        for n, move in enumerate(['-3 0', '-5 0', '-3 0', '0 0', '0 7', '0 0']):
            measure('shift-'+str(n), shift=move)
        measure('far-tp', [0,-60,128,180,0])
        measure('near-tp', [0,-60,4,180,0])
        measure('other-world', cmd='minecraft:execute in minecraft:the_nether run teleport @s 0 80 0 0 0')
        measure('return', cmd='minecraft:execute in minecraft:overworld run teleport @s 0 -60 4 180 0')
        if not self.a:
            self.command('fieldprobe clear')
        self.add('wait_displays', 0)
        self.add('network', False)
        self.barrier('radius-cleared')
        if not self.a:
            self.command('fieldprobe start trail_range native 1 walk origin')
        self.add('wait_displays', 16)
        self.add('network')
        for n, z in enumerate([6, 27, 29, 31, 27, 25, 49, 51, 47, 45, 25, 6]):
            measure('lod-'+str(n), [0,-60,z,180,3])
        if not self.a:
            self.command('fieldprobe clear')
        self.add('wait_displays', 0)
        self.add('network', False)
        self.command('gamemode creative')
        self.wait(10)
        self.record('empty')
        self.add('items')
        self.barrier('finished')

    def save(self, root):
        root.mkdir(exist_ok=True, parents=True)
        script = dict(steps=self.steps, stop_on_error=True)
        (root/(self.label+'.json')).write_text(json.dumps(script,indent=1), 'utf8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root',type=Path)
    parser.add_argument('cases',nargs='+',choices=['menus','distance'])
    args=parser.parse_args()
    for side in ('A','B'):
        s=Side(side)
        s.ready()
        for case in args.cases:
            getattr(s, case)()
        s.save(args.root)
