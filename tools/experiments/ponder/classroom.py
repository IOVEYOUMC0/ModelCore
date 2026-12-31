"""Validation for the local single-item teaching experiment."""
import re
import yaml


class ClassroomLoader(yaml.SafeLoader):
    """Never silently override earlier entries in the same mapping."""
    def construct_mapping(self, node, deep=False):
        seen = set()
        for field, _ in node.value:
            name = self.construct_object(field, deep=False)
            if not isinstance(name, str) or name in seen:
                raise ValueError(f"Duplicate or invalid key {name!r} on line {field.start_mark.line+1}")
            seen.add(name)
        return super().construct_mapping(node, deep)


def read_yaml(path):
    return yaml.load(path.read_text("utf8"), Loader=ClassroomLoader)


def identifier(name):
    if not isinstance(name, str) or not re.fullmatch(r'[a-z0-9_-]{1,48}', name):
        raise ValueError(f"Expected a short lowercase identifier, got {name!r}")
    return name


def fields(obj, allowed, name, complete=False):
    keys = set(allowed.split())
    incorrect = set(obj) ^ keys if complete else set(obj) - keys
    if incorrect:
        raise ValueError(f"Missing or unknown fields for {name}: {incorrect}")


def validate_style(style):
    fields(style, 'font scale titleSize bodySize titleColor bodyColor textAlpha shadow shadowColor tracking leading '
           'maxLines align titleAlign snap reserveDigits area width height minWidth maxWidth padding margin offsetX '
           'offsetY background backgroundAlpha borderColor border texture slice lineColor lineWidth route icon radius',
           'caption style', True)
    area = style['area']
    if not isinstance(area, list) or len(area) != 4 or not all(type(i) is int for i in area):
        raise ValueError('Use area: [left, top, right, bottom] with integer GUI pixels')
    if any(type(style[k]) is not bool for k in ('shadow', 'snap')):
        raise ValueError("Use true or false for snap and shadow")
    if any(type(style[k]) not in (int, float) for k in ('scale', 'lineWidth', 'radius', 'titleSize', 'bodySize')):
        raise ValueError("Expected numeric scale, dimensions and font sizes")


def validate(cfg, lessons):
    fields(cfg, 'lessons base fonts styles default extra fallback languages placeholders', 'classroom')
    for name, font in cfg['fonts'].items():
        fields(font, 'source bits charset extra license', identifier(name))
    for name, overrides in cfg['styles'].items():
        identifier(name)
        if overrides.get('font', cfg['base']['font']) not in cfg['fonts']:
            raise ValueError('Unknown font in style '+name)
    if not lessons or len({identifier(l['id']) for l in lessons}) != len(lessons):
        raise ValueError('Missing or duplicate lessons')
    for lesson in lessons:
        validate_lesson(lesson, cfg['styles'])


def validate_lesson(lesson, styles):
    name = identifier(lesson['id'])
    fields(lesson, 'id title model clip clipTicks range duration wait camera keys cues independent highlight '
           'fadeTicks display', name)
    if len(lesson['range']) != 2 or not all(type(n) is int for n in
            [lesson['duration'], lesson['clipTicks'], lesson['wait'], *lesson['keys'], *lesson['range']]):
        raise ValueError("Animation times must be whole ticks")
    if not 0 < lesson['duration'] < 255 or len(lesson['keys']) != 3:
        raise ValueError('Three keyframes and a 1..254 tick lesson expected')
    if not 0 <= lesson["wait"] <= lesson["duration"] or not 0 < lesson["clipTicks"] <= 255:
        raise ValueError("Invalid hold or clip length")
    if not all(0 <= t <= lesson["clipTicks"] for t in lesson["range"]):
        raise ValueError("Invalid animation range")
    if lesson['keys'] != sorted(set(lesson['keys'])) or not all(0 <= k <= lesson['duration'] for k in lesson['keys']):
        raise ValueError("Invalid keyframe")
    camera = lesson["camera"]
    fields(camera, 'rootYaw pitch scale offset yaw zoomStep', name+' camera')
    if not -90 <= camera['pitch'] <= 90 or not .01 <= camera['scale'] <= 2.55 or len(camera['offset']) != 2:
        raise ValueError("Camera pitch, scale or pan is invalid")
    lesson['yawStep'] = round(camera.get('yaw', 33.75)/5.625) % 64
    lesson['zoomStep'] = camera.get('zoomStep', 3)
    if type(lesson['zoomStep']) is not int or not 0 <= lesson['zoomStep'] <= 7:
        raise ValueError("Camera zoomStep must be an integer in [0,7]")
    if lesson.get('display') is False:  # PyYAML reads plain 'off' as false
        lesson['display'] = 'off'
    if lesson.setdefault('display', 'fixed') not in ('off', 'line', 'fixed', 'near', 'independent', 'number', 'dual'):
        raise ValueError("Unsupported opening layout")
    cues = {identifier(c['id']): c for c in lesson['cues']}
    if not cues or len(cues) != len(lesson['cues']):
        raise ValueError("Missing or duplicate cues in "+name)
    if lesson['display'] == 'independent' and 'independent' not in lesson:
        raise ValueError("Missing independent caption in "+name)
    if lesson['display'] == 'dual' and not all('companion' in c for c in lesson['cues']):
        raise ValueError("Every cue needs a companion to start in dual mode")
    starts = [c['from'] for c in lesson['cues']]+[lesson['duration']+1]
    if any(type(t) is not int for t in starts) or starts[0] != 0 or starts != sorted(set(starts)):
        raise ValueError('Cues must cover the lesson in order')
    for ix, cue in enumerate(lesson['cues']):
        fields(cue, 'id step from until target offset witness name body short companion companionAbove hint '
               'localeKey style highlight fadeTicks liveKey args', name+'/'+cue['id'])
        until = cue.setdefault('until', starts[ix+1])
        if type(until) is not int or not starts[ix] < until <= starts[ix+1]:
            raise ValueError("Cue until must be after from and no later than the next cue")
        if not all(isinstance(cue[k], str) for k in ('name','body','hint','target')):
            raise ValueError("Invalid text or target in "+cue['id'])
        if type(cue.get('companionAbove', False)) is not bool:
            raise ValueError("Expected true or false for companionAbove")
        if 'companion' in cue:
            if 'pair' not in styles or cue['companion'] not in cues:
                raise ValueError("Missing pair style or companion for "+cue['id'])
            if 'short' not in cue or 'short' not in cues[cue['companion']]:
                raise ValueError("Provide a short line for each paired cue")
        light = {**lesson.get('highlight', {}), **cue.get('highlight', {})}
        fields(light, 'mode color width strength', name+' highlight')
        if light.get('mode') is False:
            light['mode'] = 'off'
        if type(light.get('width', 1)) is not int or not 1 <= light.get('width', 1) <= 4:
            raise ValueError('Use a highlight width of 1 to 4')
        cue['highlight'] = light
