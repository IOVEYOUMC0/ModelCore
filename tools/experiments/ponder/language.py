"""Client translation keys for native controls and server-side dictionaries for Ray captions."""
import json
import re
from classroom import fields, read_yaml

STATES = ('paused', 'playing', 'reverse', 'done')
BUTTONS = ('left', 'turn', 'zoom', 'toggle', 'layout', 'previous', 'next', 'replay', 'close')
TOKEN = re.compile(r'\{[a-zA-Z0-9_.-]{1,64}\}|<arg:[a-zA-Z0-9_.-]{1,64}>|%[a-zA-Z0-9.-]{1,64}(?:_[^%\r\n]{0,128})?%')
ARG = re.compile(r'[a-zA-Z0-9_.-]{1,64}')
KEY = re.compile(r'[a-z0-9_.-]{1,128}')


def flatten(root, prefix='', result=None):
    if result is None:
        result = {}
    if not isinstance(root, dict):
        raise ValueError('A language file must contain a mapping')
    for k, value in root.items():
        key = prefix+k
        if not KEY.fullmatch(key):
            raise ValueError('Invalid key '+key)
        if isinstance(value, dict):
            flatten(value, key+'.', result)
        elif isinstance(value, str) and key not in result and len(value) <= 2048:
            result[key] = value
        else:
            raise ValueError('Duplicate, oversized or non-text translation '+key)
    return result


class Languages:
    def __init__(self, root, cfg, lessons):
        raw = {}
        for name, path in cfg['languages'].items():
            if not re.fullmatch('[a-z]{2,8}(_[a-z0-9]{2,8})?',name):
                raise ValueError('Use locale ids like en or zh_cn')
            raw[name] = flatten(read_yaml(root/path))
        fallback = cfg['fallback']
        if fallback not in raw or not 1 <= len(raw) <= 4:
            raise ValueError('Include a fallback and up to three additional languages')
        self.locales = [fallback, *(name for name in raw if name != fallback)]
        self.dictionary = {}
        self.controls = {}
        self.dynamic = {}
        self.options = cfg.get('placeholders',{})
        fields(self.options, 'papi fallback refreshTicks', 'placeholders')
        self.options.setdefault('papi',False)
        self.options.setdefault('fallback','?')
        self.options.setdefault('refreshTicks',10)
        if (type(self.options['papi']) is not bool or type(self.options['refreshTicks']) is not int or
                not 1 <= self.options['refreshTicks'] <= 1200 or not isinstance(self.options['fallback'],str) or
                not 1 <= len(self.options['fallback']) <= 16):
            raise ValueError('Invalid placeholders configuration')
        literals = {}
        for lesson in lessons:
            prefix = 'lesson.'+lesson['id']
            literals[prefix+'.title'] = lesson['title']
            for cue in [*lesson['cues'], *([lesson['independent']] if 'independent' in lesson else [])]:
                base = cue.setdefault('localeKey', prefix+'.'+cue.get('id','tip'))
                if not KEY.fullmatch(base):
                    raise ValueError('Invalid localeKey '+base)
                for field in ('name', 'body', 'short', 'hint'):
                    if field in cue:
                        key = base+'.'+field
                        if key in literals and literals[key] != cue[field]:
                            raise ValueError('Different fallback values for '+key)
                        literals[key] = cue[field]
        for name in self.locales:
            base = name.split('_')[0]
            table = {**literals, **raw[fallback], **raw.get(base,{}), **raw[name]}
            self.dictionary[name] = table
            ui = {'modelcore.lesson.'+key: table['ui.'+key] for key in ('title',*BUTTONS)}
            # Native controls use real resource-pack language keys. Only Ray uses the server catalog.
            native = {'en':'en_us','zh':'zh_cn'}.get(name,name)
            target = 'assets/modelcore/lang/'+native+'.json'
            if target not in self.controls or native==name:
                self.controls[target] = json.dumps(ui,ensure_ascii=False).encode()
            if name==fallback:
                default_controls = json.dumps(ui,ensure_ascii=False).encode()
            self.dynamic[name] = []
            for lesson in lessons:
                for cue in lesson['cues']:
                    key = cue['localeKey']
                    if any(TOKEN.search(table[key+'.'+k]) for k in ('name','body')):
                        self.dynamic[name].append(key)
                    live = cue.get('liveKey')
                    if live and live+'.body' not in table:
                        raise ValueError('Unknown liveKey '+live)
                    args = cue.get('args',{})
                    if not isinstance(args,dict) or any(not ARG.fullmatch(k) or type(v) not in (int,float,str)
                                                        or len(str(v)) > 1024 for k,v in args.items()):
                        raise ValueError('Expected named, scalar arguments in '+key)
        self.controls.setdefault('assets/modelcore/lang/en_us.json',default_controls)
        # Keep placeholders out of the glyph subset. Values from plugins need explicit extra characters.
        self.extra = self.options['fallback']+''.join(
            TOKEN.sub('',v) for table in self.dictionary.values() for k,v in table.items() if k!='ui.title' and not (k.startswith('ui.') and k[3:] in BUTTONS))
        self.extra += ''.join(str(v) for l in lessons for c in l['cues'] for v in c.get('args',{}).values())

    def caption(self, name, cue, small):
        table = self.dictionary[name]
        base = cue['localeKey']+'.'
        def text(field):
            value = table[base+field]
            # The live path formats variables per player. No unexpanded tokens on the static fallback.
            if TOKEN.search(value):
                return TOKEN.sub(lambda _: self.options['fallback'], cue[field])
            return value
        return text('name'),text('short' if small else 'body')

    def labels(self, name, lesson, cue):
        table = self.dictionary[name]
        title = table['lesson.'+lesson['id']+'.title']
        states = [table['ui.'+state].replace('{step}',str(cue['step'])) for state in STATES]
        return title,states,table[cue['localeKey']+'.hint']
