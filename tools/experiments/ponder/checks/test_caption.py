"""Regression tests for the lesson authoring path. Run with unittest discover in this directory."""
import copy
import json
import sys
import tempfile
import unittest
from pathlib import Path

import numpy as np

HERE=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(HERE))
import classroom
import language
import sheet
import typeface


class ClassroomTests(unittest.TestCase):
    def setUp(self):
        self.cfg=classroom.read_yaml(HERE/'classroom.yml')
        self.lessons=self.cfg['lessons']
        self.gears=self.lessons[0]

    def test_defaults_and_reversed_range(self):
        self.gears['range'].reverse()
        classroom.validate(self.cfg,self.lessons)
        self.assertEqual(self.gears['yawStep'],6)
        self.assertEqual(self.gears['cues'][-1]['until'],81)
        self.assertEqual(self.gears['cues'][0]['until'],14)
        self.assertEqual(self.gears['cues'][1]['from'],16)

    def test_keys(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/'file.yml'
            for text in ('a: 1\na: 2\n','a: {b: 1, b: 2}\n','null: x\n'):
                p.write_text(text,'utf8')
                with self.assertRaises(ValueError):
                    classroom.read_yaml(p)
        with self.assertRaises(ValueError):
            language.flatten({'a.b':'a','a':{'b':'b'}})

    def test_bad_fields(self):
        for change in (dict(keys=[8,8,16]),dict(duration=255),dict(wait=81),dict(display='bogus'),
                       dict(clipTicks=0),dict(typo='x'),dict(range=[0,202]),dict(highlight={'width':5})):
            with self.subTest(change=change),self.assertRaises(ValueError):
                classroom.validate_lesson({**copy.deepcopy(self.gears),**change},self.cfg['styles'])

    def test_exclusive_end_and_sorted_cues(self):
        for ix,field,value in ((0,'until',0),(0,'until',17),(1,'from',0),(2,'from',81),(0,'companion','none')):
            lesson=copy.deepcopy(self.gears)
            lesson['cues'][ix][field]=value
            with self.subTest(field=field,value=value),self.assertRaises(ValueError):
                classroom.validate_lesson(lesson,self.cfg['styles'])

    def test_style_bounds(self):
        default=self.cfg['base']
        for change in (dict(area=[83,12,161]),dict(scale=.1),dict(radius=12),dict(unknown=1),
                       dict(textAlpha=1.1),dict(alignX='center'),dict(width=0,texture="frame.png"),
                       dict(lineWidth=0),dict(padding=1.2),dict(shadow=1),dict(snap="true")):
            with self.subTest(change=change),self.assertRaises(ValueError):
                sheet.style(default,change)
        self.assertEqual(sheet.style(default,dict(scale=1.125))['bodySize'],9)

    def test_fallback(self):
        classroom.validate(self.cfg,self.lessons)
        lang=language.Languages(HERE,self.cfg,self.lessons)
        self.assertEqual(lang.locales,['zh_cn','en'])
        self.assertEqual(lang.dictionary['en']['live.hint.body'],lang.dictionary['zh_cn']['live.hint.body'])
        self.assertEqual(lang.caption('en',self.gears['cues'][2],False)[0],'Output')
        self.assertIn('输出轮',lang.extra)
        self.assertNotIn('%mcqa_rpm%',lang.extra)
        self.assertEqual(json.loads(lang.controls['assets/modelcore/lang/en_us.json'])['modelcore.lesson.close'],'Close')
        self.assertIn('2',lang.labels('en',self.gears,self.gears['cues'][2])[1][0])
        del self.cfg['languages']['en']
        lang=language.Languages(HERE,self.cfg,self.lessons)
        self.assertEqual(lang.controls['assets/modelcore/lang/en_us.json'],lang.controls['assets/modelcore/lang/zh_cn.json'])

    def test_dynamic_and_static_sources(self):
        self.gears['cues'][0]['body']='Hi {player} <arg:x> %mcqa_rpm%'
        self.cfg['placeholders']['fallback']='-'
        lang=language.Languages(HERE,self.cfg,self.lessons)
        self.assertIn('lesson.gears.input',lang.dynamic['zh_cn'])
        self.assertNotIn('lesson.gears.input',lang.dynamic['en'])
        self.assertEqual(lang.caption('zh_cn',self.gears['cues'][0],False)[1],'Hi - - -')
        self.assertEqual(language.TOKEN.findall('{a} <arg:b> %m-x_a% %m% 50%'),['{a}','<arg:b>','%m-x_a%','%m%'])

    def test_options(self):
        for opts in (dict(papi='false'),dict(refreshTicks=0),dict(refreshTicks=1201),
                     dict(refreshTicks=True),dict(fallback=''),dict(mispelled=True)):
            with self.subTest(opts=opts),self.assertRaises(ValueError):
                language.Languages(HERE,{**self.cfg,'placeholders':opts},self.lessons)
        self.gears['cues'][0]['liveKey']='missing'
        with self.assertRaisesRegex(ValueError,'Unknown liveKey'):
            language.Languages(HERE,self.cfg,self.lessons)

    def test_subsets(self):
        cp=typeface.characters('lesson',self.lessons,'甲甲乙')
        self.assertIn(ord('甲'),cp)
        self.assertIn(ord('乙'),cp)
        self.assertIn(ord('轮'),cp)
        self.assertNotIn(ord('龥'),cp)
        self.assertNotIn(10,cp)
        self.assertEqual(len(cp),len(set(cp)))
        self.assertLess(len(cp),len(typeface.characters('gb',self.lessons)))
        self.assertIn(ord('龥'),typeface.characters('cjk',self.lessons))

    def test_quantization_and_duplicate_elimination(self):
        # A repeated tile and a separate advance for identical ink.
        pixels=np.arange(256,dtype=np.uint8).reshape(16,16)
        wanted=sorted(set(map(ord,typeface.REQUIRED+'xy')))
        glyphs={n:(pixels,4) for n in wanted}
        glyphs[ord('y')]=(pixels,5)
        face=typeface.Face('test',16,glyphs)
        for bits in (1,2,4,8):
            with self.subTest(bits=bits):
                raw,table,report=typeface.compress(face,wanted,bits)
                self.assertEqual(report['unique'],2)
                self.assertEqual(report['duplicates'],len(wanted)-2)
                self.assertNotEqual(table['glyphs'][ord('x')],table['glyphs'][ord('y')])
                self.assertEqual(len(raw),2*256*bits//8)
                # Emulate the RGB24 scalar fetch used in the fragment stage, including texel crossings.
                encoded=raw.tobytes()+bytes(2)
                for n in range(512):
                    bit=n*bits
                    pos=3*(bit//24)
                    rgb=int.from_bytes(encoded[pos:pos+3],'little')
                    self.assertEqual((rgb>>(bit%24)) & (2**bits-1),round((n%256)*(2**bits-1)/255))
        with self.assertRaises(ValueError):
            typeface.compress(face,wanted,3)

    def test_missing(self):
        wanted=sorted(set(map(ord,typeface.REQUIRED)))
        face=typeface.Face('test',16,{n:(np.full((16,16),255,dtype=np.uint8),4) for n in wanted})
        _,_,stats=typeface.compress(face,[*wanted,0x20000],1)
        self.assertEqual(stats['missing'],['U+20000'])
        del face.glyphs[ord('?')]
        with self.assertRaisesRegex(ValueError,'Required character'):
            typeface.compress(face,wanted,1)

    def test_optional_outline(self):
        import os
        source=os.environ.get('MODELCORE_TEST_FONT')
        if not source:
            self.skipTest('Optional local outline font, set MODELCORE_TEST_FONT')
        f=typeface.outline(Path(source),list(map(ord,'j中文')))
        self.assertIn(ord('j'),f.glyphs)
        self.assertGreater(np.count_nonzero(f.glyphs[ord('j')][0]),0)
        self.assertTrue(set(map(ord,'中文')).issubset(f.glyphs))


if __name__=='__main__':
    unittest.main()
