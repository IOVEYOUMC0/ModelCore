"""The same visual checkpoints for vanilla, Sodium, and Iris on the shared 26.3 server."""
import argparse
import json
from pathlib import Path

from pair import Side


def script(iris=False):
    s=Side('A')
    s.wait(20)
    s.command('gamemode creative')
    s.wait()
    s.add('tp',[0,-60,0,0,0])
    s.command('weather clear')
    s.add('time','noon')
    s.add('items')
    s.add('wait_displays',0)

    def menu():
        s.open('inspectrover door fit')
        s.click(44)
        s.record('outline')
        s.click(48)
        s.record('half')
        s.click(48)
        s.record('open')
        s.click(52)
        s.record('anchor')
        s.click(53)
        s.open('fieldprobe tooltip trail_rover')
        s.steps.append(dict(slot=10,hover=True))
        s.wait()
        s.record('tooltip')
        s.add('close_screen')
        s.wait()

    if iris:
        s.add('iris_status')
    menu()
    s.add('hide_hud')
    s.add('time','midnight')
    for action in ['spawn','beam']:
        s.command('rover '+action)
        s.wait(12)
    s.add('tp',[0,-60,10,180,4])
    s.wait(25)
    s.record('unlit')
    s.command('rover lights')
    s.wait(18)
    s.record('lit')
    s.add('time','noon')
    s.add('tp',[-4,-60,8,-135,6])
    s.wait(25)
    s.record('side')
    s.command('rover door')
    s.wait(24)
    s.record('open-native')
    s.command('rover remove')
    s.add('wait_displays',0)
    s.add('tp',[0,-60,6,180,5])
    s.wait(10)
    for mode in ['native','ray']:
        s.command('fieldprobe start trail_rover '+mode+' 1 still origin')
        s.wait(28)
        s.command('fieldprobe status')
        s.record(mode)
        if mode=='ray':
            s.add('reload')
            s.wait(30)
            if iris:
                s.add('iris_status')
            s.record('ray-reload')
        s.command('fieldprobe clear')
        s.add('wait_displays',0)
    s.add('hide_hud',False)
    s.open('inspectrover door fit')
    s.click(44)
    s.record('outline-reload')
    s.click(53)
    s.add('state')
    s.add('items')
    return dict(steps=s.steps,stop_on_error=True,options={'maxFps':60})


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output',type=Path)
    parser.add_argument('--iris',action='store_true')
    args=parser.parse_args()
    args.output.write_text(json.dumps(script(args.iris),indent=1),'utf8')
