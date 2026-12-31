(function () {
    'use strict'
    const assert = (ok, reason) => { if (!ok) throw new Error(reason) }
    const copy = value => JSON.parse(JSON.stringify(value))
    function object(value) {
        assert(value && typeof value === 'object' && !Array.isArray(value), 'Expected a mapping')
        return value
    }
    const word = (value, id = false) => {
        const pattern = id ? /^(?!.*\.\.)[a-z0-9_.-]{0,63}[a-z0-9_-]$/ : /^[A-Za-z0-9_.:/-]{1,64}$/
        assert(typeof value === 'string' && pattern.test(value) &&
            !['constructor', '__proto__', 'prototype'].includes(value), 'Invalid name: ' + value)
        return value
    }
    function section(parent, key) {
        if (!Object.hasOwn(parent, key)) parent[key] = {}
        return object(parent[key])
    }
    // Exact matching contact planes only. This is not a proof that faces are always hidden.
    function contacts(cubes, owners) {
        const planes = new Map()
        let faces = 0
        for (const cube of cubes) {
            if (cube.inflate || cube.rotation?.some(v => v !== 0) ||
                cube.stretch?.some(v => v !== 1) || !cube.from || !cube.to ||
                cube.from.some((v, i) => v >= cube.to[i])) continue
            for (let i = 0; i < 3; i++) {
                const rest = axis => axis.filter((v, j) => j !== i)
                for (let side = 0; side < 2; side++) {
                    const dir = ['west', 'east', 'down', 'up', 'north', 'south'][i * 2 + side]
                    if (cube.faces && cube.faces[dir]?.texture == null) continue
                    const key = JSON.stringify([owners.get(cube.uuid), i, side ? cube.to[i] : cube.from[i],
                        rest(cube.from), rest(cube.to)])
                    const mask = planes.get(key) || 0
                    if (mask === (1 << (1 - side))) faces += 2
                    planes.set(key, mask | (1 << side))
                }
            }
        }
        return faces
    }

    function inspect(doc, id) {
        word(id, true)
        const file = id + '.bbmodel', key = 'model:' + id
        const diagnostics = [], nodes = [], owners = new Map(), seen = new Set()
        const issues = (uuid, path, reason, suggestion) =>
            diagnostics.push({level: 'warning', key, file, reason, suggestion, uuid, path})
        const groups = new Map((doc.groups || []).map(b => [b.uuid, b]))
        const visit = (entries, parent, depth) => {
            assert(depth <= 256, 'Group nesting exceeds 256')
            for (let row of entries) {
                if (typeof row === 'string') {
                    if (!groups.has(row)) { owners.set(row, parent); continue }
                    row = groups.get(row)
                }
                const bone = {...groups.get(row.uuid), ...row}
                if (bone.export === false) continue
                assert(!seen.has(bone.uuid), 'Duplicate or cyclic group ' + bone.uuid)
                seen.add(bone.uuid)
                const name = String(bone.name || '')
                const path = parent + '/' + name
                assert(nodes.length < 5000 && path.length <= 4096, 'Too many bones or excessive path length')
                if (!name || name.includes('/')) issues(bone.uuid, path, 'Invalid path segment', 'Rename the group')
                nodes.push({uuid: bone.uuid, path})
                visit(bone.children || [], path, depth + 1)
            }
        }
        visit(doc.outliner || [], '', 0)
        const paths = new Set()
        for (const node of nodes) {
            if (paths.has(node.path)) issues(node.uuid, node.path, 'Ambiguous bone', 'Give sibling bones unique names')
            paths.add(node.path)
        }
        const moving = new Set()
        for (const clip of doc.animations || []) {
            for (const [uuid, animator] of Object.entries(clip.animators || {})) {
                if (animator.type && animator.type !== 'bone' || !animator.keyframes?.length) continue
                if (seen.has(uuid)) moving.add(uuid)
                else issues(uuid, animator.name || '', 'Unbound animation track in ' + clip.name, 'Rebind or remove this track')
            }
        }
        const cubes = (doc.elements || []).filter(e => (e.type || 'cube') === 'cube' && e.export !== false)
        const bytes = (doc.textures || []).reduce((sum, t) =>
            sum + 4 * (t.width || doc.resolution?.width || 0) * (t.height || doc.resolution?.height || 0), 0)
        const row = {id, key, file, cubes: cubes.length, bones: nodes.length, nodes,
            candidateHiddenFaces: contacts(cubes, owners), dynamicBones: moving.size,
            textureBytesRGBA: bytes, clips: (doc.animations || []).map(c => c.name)}
        return {schema: 1, ok: true, models: [row], diagnostics}
    }

    // Edit only the JSON subset of YAML in a private buffer. Never touch Project, Cube or Group data.
    class Config {
        constructor() { this.current = {}; this.past = []; this.future = [] }
        commit(next) {
            assert(JSON.stringify(next).length <= 1048576, 'ModelCore companion file exceeds 1 MiB')
            this.past.push(this.current)
            if (this.past.length > 20) this.past.shift()
            this.future.length = 0
            this.current = next
        }
        load(text) {
            const next = object(JSON.parse(text))
            for (const key of ['roles', 'component-tags']) if (Object.hasOwn(next, key)) object(next[key])
            this.commit(next)
        }
        save() { return JSON.stringify(this.current, null, 2) + '\n' }
        undo() {
            if (!this.past.length) return
            this.future.push(this.current)
            this.current = this.past.pop()
        }
        redo() {
            if (!this.future.length) return
            this.past.push(this.current)
            this.current = this.future.pop()
        }
        bind(report, id, path, slot, tag) {
            word(id, true)
            assert(slot || tag, 'Enter a slot or a tag')
            assert(report.models[0].nodes.filter(n => n.path === path).length === 1 &&
                !report.diagnostics.some(d => d.path === path), 'Missing or ambiguous bone path')
            const next = copy(this.current)
            if (slot) {
                const role = section(section(next, 'roles'), id)
                if (role.role == null) role.role = 'modelcore:actor'
                const point = section(section(role, 'slots'), word(slot))
                point.point = path
            }
            if (tag) {
                const tags = section(section(next, 'component-tags'), id)
                word(tag)
                const paths = Object.hasOwn(tags, tag) ? tags[tag] : []
                assert(Array.isArray(paths), 'Expected tag paths')
                tags[tag] = [...new Set([...paths, path])]
            }
            this.commit(next)
        }
    }
    // JSON v1 is the interchange format. Geometry and playback controls stay in the editor.
    const actions = {
        show: 'target', hide: 'target', move: 'target from to duration', rotate: 'target from to duration',
        scale: 'target from to duration', play: 'target clip from to duration',
        parameter: 'target key from value duration', style: 'target anchor color style',
        highlight: 'target anchor color style', camera: 'from to duration', overview: 'from duration',
        focus: 'target anchor from to duration', annotate: 'target anchor key text zh', item: 'target item',
        text: 'key text zh', hint: 'key text zh', wait_for_input: 'key text zh', mark: ''
    }
    const localId = /^[a-z0-9_][a-z0-9_.-]{0,63}$/
    const modelId = /^(?:[a-z0-9_.-]+:)?[a-z0-9_][a-z0-9_./-]{0,127}$/
    const styles = ['none', 'tint', 'dim', 'outline', 'outline_two', 'isolate', 'explode']
    const nodeInfo = value => typeof value === 'string' ? {model: value} : object(value)
    const cameraOf = doc => [doc.camera?.yaw ?? 0, doc.camera?.pitch ?? 20, doc.camera?.zoom ?? 1]
    const sizeOf = text => new TextEncoder().encode(text).length
    function parseScene(text) {
        assert(sizeOf(text) <= 1048576, 'Scene exceeds 1 MiB')
        // JSON.parse silently overwrites duplicate keys. Reject them before accepting a file for editing.
        const parsed = JSON.parse(text), stack = []
        let tokens = 0
        for (const [token] of text.matchAll(/"(?:[^"\\]|\\.)*"\s*:?|[{}[\]]|[^\s,:"{}[\]]+/g)) {
            assert(++tokens <= 65536 && stack.length <= 64, 'Excessive scene complexity')
            if (token === '{' || token === '[') stack.push(new Set())
            else if (token === '}' || token === ']') stack.pop()
            else if (token.endsWith(':')) {
                const k = JSON.parse(token.slice(0, -1))
                assert(!stack.at(-1).has(k), 'Duplicate field ' + k)
                stack.at(-1).add(k)
            }
        }
        compileScene(parsed)
        return parsed
    }
    function compileScene(doc, draft = false) {
        let path = '$'
        const fail = (ok, why) => assert(ok, path + ' ' + why)
        const keys = (val, allowed) => {
            fail(val && typeof val === 'object' && !Array.isArray(val), 'expected an object')
            for (const key of Object.keys(val)) fail(allowed.split(' ').includes(key), 'unknown field ' + key)
        }
        const num = (v, lo, hi, field, integer = false) => {
            fail(Number.isFinite(v) && v >= lo && v <= hi && (!integer || Number.isInteger(v)),
                field + ' requires ' + lo + '..' + hi + (integer ? ' (integer)' : ''))
            return v
        }
        const id = (k, namespaced = false) => fail(typeof k === 'string' && modelId.test(k) &&
            !k.includes('..') && !k.includes('//') && (!namespaced || k.includes(':')), 'invalid ID ' + k)
        const plain = v => fail(typeof v === 'string' && v.length <= 256 && !/[\x00-\x1f\x7f-\x9f]/.test(v), 'expected plain text')
        keys(doc, 'version id backend duration models parameters camera timeline')
        fail(doc.version === 1, 'expected scene version 1')
        id(doc.id, true)
        num(doc.duration, 1, 72000, 'duration', true)
        fail(['any', 'native', 'ray'].includes(doc.backend === undefined ? 'any' : doc.backend), 'invalid backend')
        if (Object.hasOwn(doc, 'camera')) keys(doc.camera, 'yaw pitch zoom')
        const camera = cameraOf(doc)
        const limits = [[-3600, 3600], [-70, 70], [.25, 3.36]]
        for (const [i, k] of ['yaw', 'pitch', 'zoom'].entries())
            if (doc.camera && Object.hasOwn(doc.camera, k)) num(doc.camera[k], ...limits[i], k)
        const models = object(doc.models), params = doc.parameters === undefined ? {} : object(doc.parameters)
        fail(Object.keys(models).length <= 128 && (draft || Object.keys(models).length), 'declare 1..128 models')
        fail(Object.keys(params).length <= 128, 'too many parameters')
        for (const [key, raw] of Object.entries(models)) {
            path = '$.models.' + key
            fail(localId.test(key) && !['__proto__', 'constructor', 'prototype'].includes(key), 'invalid node ID')
            const node = nodeInfo(raw)
            keys(node, 'model parent viewport visible')
            id(node.model)
            if (Object.hasOwn(node, 'visible')) fail(typeof node.visible === 'boolean', 'expected boolean visibility')
            if (Object.hasOwn(node, 'viewport')) fail(typeof node.viewport === 'string' &&
                /^[a-z0-9_.-]{0,48}$/.test(node.viewport), 'invalid viewport')
            const visited = new Set()
            for (let parent = key; parent !== '' && parent !== undefined; parent = nodeInfo(models[parent]).parent) {
                fail(typeof parent === 'string' && Object.hasOwn(models, parent), 'missing parent ' + parent)
                fail(!visited.has(parent), 'parent cycle at ' + parent)
                visited.add(parent)
            }
        }
        for (const [key, p] of Object.entries(params)) {
            path = '$.parameters.' + key
            id(key)
            fail(!/^(scene|view|param):/.test(key), 'reserved parameter')
            keys(p, 'min max default unit')
            num(p.min, -1e9, 1e9, 'min')
            num(p.max, -1e9, 1e9, 'max')
            fail(p.min < p.max, 'empty parameter range')
            if (Object.hasOwn(p, 'default')) num(p.default, p.min, p.max, 'default')
            if (Object.hasOwn(p, 'unit')) plain(p.unit)
        }
        path = '$.timeline'
        const list = doc.timeline, tracks = [], waits = new Set(), marks = new Set()
        fail(Array.isArray(list) && (draft || list.length) && list.length <= 2048, 'declare 1..2048 actions')
        for (const [index, e] of list.entries()) {
            path = '$.timeline[' + index + '] tick ' + e?.tick + ' (' + (e?.target || e?.action) + ')'
            fail(e && typeof e.action === 'string' && Object.hasOwn(actions, e.action), 'unknown action')
            const {action, tick, duration = 0, target = '', priority = 0} = e
            keys(e, 'tick action step priority ' + actions[action])
            num(tick, 0, doc.duration, 'tick', true)
            num(duration, 0, doc.duration - tick, 'duration', true)
            num(priority, -1024, 1024, 'priority', true)
            for (const k of ['key', 'clip', 'text', 'zh', 'anchor', 'target']) if (Object.hasOwn(e, k)) plain(e[k])
            if (Object.hasOwn(e, 'anchor')) fail(e.anchor.trim(), 'empty anchor')
            if (actions[action].startsWith('target') && (action !== 'parameter' || target))
                fail(Object.hasOwn(models, target), 'unknown target ' + target)
            if (e.step !== undefined || action === 'mark') {
                id(e.step, true)
                fail(!marks.has(e.step), 'duplicate step ' + e.step)
                marks.add(e.step)
            }
            if (['annotate', 'text', 'hint'].includes(action) || e.text || e.zh) {
                id(e.key)
                fail(e.text?.trim(), 'supply fallback text')
            }
            const add = (key, a, b = a) => tracks.push({tick, duration, priority, index, key, a, b})
            const prefix = target + '/'
            const scalar = (key, lo, hi, from, to, name = 'to') => {
                const value = (k, d) => num(e[k] === undefined ? d : e[k], lo, hi, k)
                add(key, value('from', from), value(name, to))
            }
            const vector = (key, ranges, start, end) => {
                const source = e.from === undefined ? start : e.from
                const dest = end || e.to
                for (const v of [source, dest]) fail(Array.isArray(v) && v.length === 3, 'expected three coordinates')
                for (let i = 0; i < 3; i++)
                    add(key + i, num(source[i], ...ranges[i], 'from'), num(dest[i], ...ranges[i], 'to'))
            }
            switch (action) {
                case 'show': case 'hide': add(prefix + 'visible', action === 'show'); break
                case 'rotate': case 'move': {
                    const max = action === 'rotate' ? 36000 : 4096
                    vector(prefix + action, Array(3).fill([-max, max]), [0, 0, 0])
                    break
                }
                case 'scale': scalar(prefix + 'scale', .001, 128, 1); break
                case 'play':
                    fail(e.clip?.trim(), 'missing clip')
                    add(prefix + 'clip', e.clip)
                    scalar(prefix + 'phase', 0, 1, 0, duration ? 1 : 0)
                    break
                case 'parameter': {
                    fail(Object.hasOwn(params, e.key), 'unknown parameter ' + e.key)
                    const p = params[e.key]
                    scalar(prefix + 'parameter/' + e.key, p.min, p.max, p.default ?? p.min, undefined, 'value')
                    break
                }
                case 'highlight': case 'style':
                    fail(styles.includes(e.style === undefined ? 'tint' : e.style), 'invalid style')
                    fail(e.style === 'none' || e.anchor, 'missing style anchor')
                    fail(e.color === undefined || typeof e.color === 'string' && /^#[0-9a-fA-F]{6}$/.test(e.color), 'expected #RRGGBB')
                    add(prefix + 'style', e)
                    break
                case 'focus':
                    add('/target', e)
                    scalar('/focus', 0, 1, 0, 1)
                    break
                case 'overview': case 'camera':
                    if (action === 'overview') { add('/target', null); add('/focus', 0) }
                    vector('/camera', limits, camera, action === 'overview' ? camera : undefined)
                    break
                case 'item': id(e.item); add(prefix + 'item', e.item); break
                case 'annotate': add(prefix + 'annotation', e); break
                case 'text': add('/caption', e); break
                case 'wait_for_input':
                    fail(tick > 0 && !waits.has(tick), 'use one wait per positive tick')
                    waits.add(tick)
                    add('/wait', e)
                    break
            }
        }
        fail(tracks.length <= 4096, 'more than 4096 tracks')
        // Higher priority wins. For equal priority, later start then later source row wins.
        tracks.sort((a, b) => a.priority - b.priority || a.tick - b.tick || a.index - b.index)
        return {camera, tracks, waits: [...waits].sort((a, b) => a - b)}
    }
    function sampleScene(doc, compiled, tick) {
        const fields = new Map()
        for (const {tick: t, duration, key, a, b} of compiled.tracks) {
            if (tick < t) continue
            fields.set(key, tick >= t + duration || a === b ? b : a + (b - a) * ((tick - t) / duration))
        }
        const vector = (k, def = [0, 0, 0]) => def.map((v, i) => fields.get(k + i) ?? v)
        const nodes = Object.create(null)
        for (const [key, raw] of Object.entries(doc.models)) {
            const spec = nodeInfo(raw), get = k => fields.get(key + '/' + k)
            const focus = fields.get('/target')
            nodes[key] = {...spec, visible: get('visible') ?? spec.visible ?? true, move: vector(key + '/move'),
                rotate: vector(key + '/rotate'), scale: get('scale') ?? 1, clip: get('clip') || '',
                phase: get('phase') ?? 0, style: get('style'), annotation: get('annotation'), item: get('item'),
                focus: focus?.target === key ? fields.get('/focus') : 0,
                anchor: focus?.target === key ? focus.anchor : ''}
        }
        const parameter = (node, key) => fields.get(node + '/parameter/' + key) ??
            fields.get('/parameter/' + key) ?? doc.parameters[key].default ?? doc.parameters[key].min
        return {tick, nodes, camera: vector('/camera', compiled.camera),
            caption: fields.get('/caption'), wait: fields.get('/wait'), parameter}
    }

    class SceneEditor extends Config {
        constructor() {
            super()
            this.current = {version: 1, id: 'example:lesson', duration: 200, models: {}, timeline: []}
            this.geometry = new Map()
            this.tick = 0
            this.rate = 1
            this.reset()
        }
        reset() {
            this.compiled = compileScene(this.current, true)
            this.seek(Math.min(this.tick, this.current.duration))
        }
        commit(doc) {
            compileScene(doc, true)
            assert(sizeOf(JSON.stringify(doc)) <= 1048576, 'Scene exceeds 1 MiB')
            super.commit(doc)
            this.reset()
        }
        edit(change) {
            const doc = copy(this.current)
            change(doc)
            this.commit(doc)
        }
        load(text) {
            this.commit(parseScene(text))
            this.seek(0)
        }
        save() {
            compileScene(this.current)
            const text = super.save()
            return sizeOf(text) <= 1048576 ? text : JSON.stringify(this.current)
        }
        undo() { super.undo(); this.reset() }
        redo() { super.redo(); this.reset() }
        node(key, spec, update = false) {
            this.edit(doc => {
                assert(Object.hasOwn(doc.models, key) === update, update ? 'Missing node ' + key : 'Duplicate node ' + key)
                assert(key !== '__proto__', 'Invalid node ID')
                doc.models[key] = copy(spec)
            })
        }
        removeNode(key) {
            this.edit(doc => {
                assert(Object.hasOwn(doc.models, key), 'Unknown node ' + key)
                // A dependent action or child makes the entire edit fail validation.
                delete doc.models[key]
            })
        }
        keyframe(event, index = -1) {
            this.edit(doc => {
                assert(Number.isInteger(index) && index >= -1 && index < doc.timeline.length, 'Select a keyframe')
                if (index === -1) doc.timeline.push(copy(event))
                else if (event === null) doc.timeline.splice(index, 1)
                else doc.timeline[index] = copy(event)
            })
        }
        position(key, to) {
            const tick = Math.round(this.tick), rows = this.current.timeline
            const i = rows.findLastIndex(row => row.action === 'move' && row.target === key && row.tick === tick)
            const prev = i >= 0 ? rows[i] : {tick, action: 'move', target: key}
            this.keyframe({...prev, to}, i)
        }
        align(key, other, axis) {
            const {nodes} = this.sample()
            assert(nodes[key] && nodes[other] && [0, 1, 2].includes(axis), 'Select two nodes and an axis')
            assert((nodes[key].parent || '') === (nodes[other].parent || ''), 'Align nodes in the same parent space')
            const to = nodes[key].move.slice()
            to[axis] = nodes[other].move[axis]
            this.position(key, to)
        }
        sample(tick = this.tick) {
            assert(Number.isFinite(tick) && tick >= 0 && tick <= this.current.duration, 'Invalid scene time')
            return sampleScene(this.current, this.compiled, tick)
        }
        seek(tick) {
            const state = this.sample(tick)
            this.tick = tick
            this.playing = this.waiting = false
            return state
        }
        play(rate = this.rate) {
            assert(Number.isFinite(rate) && rate !== 0 && Math.abs(rate) <= 16, 'Invalid rate')
            this.rate = rate
            this.waiting = false
            this.playing = true
        }
        pause() { this.playing = false }
        advance(elapsed) {
            assert(Number.isFinite(elapsed) && elapsed >= 0, 'Invalid time delta')
            if (!this.playing) return this.sample()
            const next = Math.max(0, Math.min(this.current.duration, this.tick + this.rate * elapsed))
            const stop = this.rate > 0 ? this.compiled.waits.find(t => t > this.tick && t <= next)
                : this.compiled.waits.findLast(t => t < this.tick && t >= next)
            this.tick = stop ?? next
            this.waiting = stop !== undefined
            if (this.waiting || next === (this.rate > 0 ? this.current.duration : 0)) this.pause()
            return this.sample()
        }
    }


    function modelGeometry(raw) {
        const cubes = [], anchors = new Map()
        const xyz = v => {
            assert(Array.isArray(v) && v.length === 3 && v.every(x => Number.isFinite(x) && Math.abs(x) <= 1e6),
                'Expected three finite coordinates')
            return v.slice()
        }
        const anchor = (k, p) => { if (k && !anchors.has(k)) anchors.set(k, xyz(p || [0, 0, 0])) }
        function add(a, b, group, pivot, rotation) {
            assert(cubes.length < 65536, 'Too many preview cubes')
            cubes.push({a: xyz(a), b: xyz(b), group, pivot: pivot && xyz(pivot), rotation: rotation && xyz(rotation)})
        }
        if (raw['minecraft:geometry']) {
            const entries = raw['minecraft:geometry']
            assert(entries.length === 1, 'Select a single Bedrock geometry')
            for (const bone of entries[0].bones) {
                anchor(bone.name, bone.pivot)
                for (const [key, val] of Object.entries(bone.locators || {})) anchor(key, val.offset || val)
                for (const c of bone.cubes || []) {
                    const end = xyz(c.size).map((v, i) => v + c.origin[i])
                    add(c.origin, end, bone.name, c.pivot || bone.pivot, c.rotation)
                }
            }
        } else {
            // Blockbench v4/v5 use embedded groups and UUID references respectively.
            const report = inspect(raw, 'preview')
            const groups = new Map((raw.groups || []).map(x => [x.uuid, x]))
            const owners = new Map()
            function visit(nodes, parent, depth) {
                assert(depth <= 256, 'Group tree too deep')
                for (const ref of nodes) {
                    const g = typeof ref === 'string' ? groups.get(ref) : {...groups.get(ref.uuid), ...ref}
                    if (g && g.export !== false) {
                        anchor(g.name, g.origin)
                        visit(g.children || [], g.name, depth + 1)
                    } else if (!g) owners.set(ref, parent)
                }
            }
            visit(raw.outliner || [], '', 0)
            for (const item of raw.elements || []) {
                if (item.export === false) continue
                if (item.type === 'locator') anchor(item.name, item.position)
                if (item.from && item.to) add(item.from, item.to, owners.get(item.uuid) || item.name, item.origin, item.rotation)
            }
            for (const n of report.models[0].nodes) anchor(n.path.slice(1), anchors.get(n.path.split('/').at(-1)))
        }
        assert(cubes.length, 'No box geometry found. Mesh-only files can still be referenced by ID.')
        return {cubes, anchors}
    }

    // Only a local preview of Java structure NBT. The runtime remains responsible for block mapping.
    async function structureGeometry(data, palette = 0) {
        const limit = 8 * 1024 * 1024
        let bytes = new Uint8Array(data)
        assert(bytes.length <= limit, 'Structure exceeds 8 MiB')
        if (bytes[0] === 31 && bytes[1] === 139) {
            const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip')).getReader()
            const target = new Uint8Array(limit)
            let n = 0
            try {
                while (true) {
                    const result = await stream.read()
                    if (result.done) break
                    assert(n + result.value.length <= limit, 'Structure expands beyond 8 MiB')
                    target.set(result.value, n)
                    n += result.value.length
                }
            } finally { await stream.cancel() }
            bytes = target.subarray(0, n)
        }
        const input = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
        const decoder = new TextDecoder('utf8', {fatal: true})
        let offset = 0, remaining = 1000000
        const take = size => {
            const start = offset
            offset += size
            assert(size >= 0 && offset <= bytes.length, 'Truncated NBT at ' + start)
            return start
        }
        const byte = () => input.getUint8(take(1))
        const int = () => input.getInt32(take(4))
        const string = () => {
            const len = input.getUint16(take(2))
            return decoder.decode(bytes.subarray(take(len), offset))
        }
        function read(tag, depth) {
            assert(depth <= 64 && --remaining >= 0, 'Excessive structure nesting or size')
            if (tag === 1) return input.getInt8(take(1))
            if (tag === 2) return input.getInt16(take(2))
            if (tag === 3) return int()
            if (tag === 4 || tag === 5 || tag === 6) { take(tag === 5 ? 4 : 8); return null }
            if (tag === 8) return string()
            if (tag === 10) {
                const value = Object.create(null)
                for (let type; (type = byte());) {
                    const key = string()
                    assert(!Object.hasOwn(value, key), 'Duplicate NBT key ' + key)
                    value[key] = read(type, depth + 1)
                }
                return value
            }
            if (tag === 9) {
                const type = byte(), count = int()
                assert(count >= 0 && count <= remaining, 'Invalid NBT list')
                return Array.from({length: count}, () => read(type, depth + 1))
            }
            assert([7, 11, 12].includes(tag), 'Unknown NBT tag ' + tag)
            take(int() * (tag === 7 ? 1 : tag === 11 ? 4 : 8))
            return null
        }
        assert(byte() === 10, 'Expected Java structure NBT')
        string()
        const root = read(10, 0)
        assert(offset === bytes.length && Array.isArray(root.size) && root.size.length === 3 &&
            root.size.every(n => Number.isInteger(n) && n >= 1 && n <= 512) &&
            root.size.reduce((a, b) => a * b, 1) <= 65536, 'Invalid structure extent or trailing data')
        assert(Object.hasOwn(root, 'palette') !== Object.hasOwn(root, 'palettes'), 'Expected one palette source')
        const variants = root.palettes ?? [root.palette]
        assert(Number.isInteger(palette) && Array.isArray(variants) && Array.isArray(variants[palette]) &&
            variants.every(p => Array.isArray(p) && p.length === variants[0].length && p.length <= 65536),
            'Missing or inconsistent palette')
        const cubes = [], seen = new Set(), anchors = new Map([['platform', [0, 0, 0]]])
        for (const {pos, state} of root.blocks) {
            assert(Array.isArray(pos) && pos.length === 3 && pos.every((v, i) => Number.isInteger(v) &&
                v >= 0 && v < root.size[i]) && !seen.has(pos.join()) && Number.isInteger(state), 'Invalid block at ' + pos)
            seen.add(pos.join())
            const block = variants[palette][state]?.Name
            assert(typeof block === 'string' && /^[a-z0-9_.-]+:[a-z0-9_./-]+$/.test(block), 'Invalid block state ' + state)
            if (!/^minecraft:(cave_|void_)?air$/.test(block))
                cubes.push({a: pos, b: pos.map(n => n + 1), group: 'platform', block})
        }
        assert(cubes.length, 'No non-air blocks')
        return {cubes, anchors}
    }


    function animationTracks(raw) {
        const clips = new Map()
        for (const [name, clip] of Object.entries(object(raw.animations))) {
            const bones = new Map()
            for (const [bone, channels] of Object.entries(clip.bones || {})) {
                const sampled = {}
                for (const key of ['position', 'rotation', 'scale']) {
                    const attr = channels[key]
                    if (!attr) continue
                    const frames = Array.isArray(attr) ? [[0, attr]] : Object.entries(attr)
                    sampled[key] = frames.map(([t, v]) => {
                        assert(Number.isFinite(+t) && Array.isArray(v) && v.length === 3 && v.every(Number.isFinite),
                            name + '/' + bone + ': preview accepts numeric XYZ tracks only')
                        return [+t, v.slice()]
                    }).sort((a, b) => a[0] - b[0])
                }
                bones.set(bone, sampled)
            }
            clips.set(name, {bones, length: Number(clip.animation_length) || 0})
        }
        return clips
    }
    function sampleVector(track, time, fallback) {
        if (!track?.length) return fallback
        if (time <= track[0][0]) return track[0][1]
        const i = track.findIndex(k => k[0] >= time)
        if (i < 0) return track.at(-1)[1]
        const [t0, a] = track[i - 1], [t1, b] = track[i]
        return a.map((v, n) => v + (b[n] - v) * (time - t0) / (t1 - t0))
    }
    function spin([x, y, z], [rx, ry, rz]) {
        const a = rx * Math.PI / 180, b = ry * Math.PI / 180, c = rz * Math.PI / 180
        const xx = x * Math.cos(c) - y * Math.sin(c), yy = x * Math.sin(c) + y * Math.cos(c)
        const zz = z * Math.cos(b) - xx * Math.sin(b)
        return [z * Math.sin(b) + xx * Math.cos(b), yy * Math.cos(a) - zz * Math.sin(a),
            yy * Math.sin(a) + zz * Math.cos(a)]
    }

    // Editor-only orthographic approximation. Never insert a temporary object into the author's scene.
    function drawStage(canvas, editor, selected, drag) {
        const g = canvas.getContext('2d'), W = canvas.width, H = canvas.height
        const state = editor.sample(), boxes = new Map()
        const color = ['#69c9ca', '#739ecc', '#a697ea', '#83be97', '#e78575']
        const zero = [0, 0, 0]
        g.fillStyle = '#161b23'
        g.fillRect(0, 0, W, H)
        g.strokeStyle = '#29323e'
        for (let x = 0; x < W; x += 24) g.strokeRect(x, 0, 0, H)
        for (let y = 0; y < H; y += 24) g.strokeRect(0, y, W, 0)
        const visible = Object.entries(state.nodes).filter(([, n]) => {
            for (; n; n = state.nodes[n.parent]) if (!n.visible) return false
            return true
        })
        const [yaw, pitch, zoom] = state.camera
        const cols = Math.min(3, Math.max(1, visible.filter(([, n]) => !n.parent).length))
        const w = W / cols, h = H - 46
        let slot = 0
        // Walk parents first regardless of JSON source order. Dragging is measured in stage units.
        const layout = new Map()
        function origin(id) {
            if (layout.has(id)) return layout.get(id)
            const n = state.nodes[id]
            const base = n.parent ? origin(n.parent) : [(slot++ % cols + .5) * w, h / 2 + 9]
            const p = drag?.id === id ? drag.move : n.move
            const xy = [base[0] + p[0] * 36, base[1] - p[1] * 36]
            layout.set(id, xy)
            return xy
        }
        const shown = visible.slice(0, 9)
        for (const [i, [id, n]] of shown.entries()) {
            const [cx, cy] = origin(id)
            const mesh = editor.geometry.get(n.model)
            const cubes = mesh?.cubes || [{a: [-1, -1, -1], b: [1, 1, 1], group: ''}]
            if (!mesh?.bounds) {
                const min = [Infinity, Infinity, Infinity], max = min.map(v => -v)
                for (const cube of cubes) for (let j = 0; j < 3; j++) {
                    min[j] = Math.min(min[j], cube.a[j], cube.b[j])
                    max[j] = Math.max(max[j], cube.a[j], cube.b[j])
                }
                if (mesh) mesh.bounds = {center: min.map((v, j) => (v + max[j]) / 2),
                    size: Math.max(.001, ...min.map((v, j) => max[j] - v))}
            }
            const {center, size} = mesh?.bounds || {center: zero, size: 2}
            const radius = Math.min(w, h) * .33
            const scale = radius * 2 * n.scale * zoom * (1 + n.focus * .4) / size
            const centerOn = mesh?.anchors.get(n.anchor) || center
            const pivot = center.map((v, i) => v + (centerOn[i] - v) * n.focus)
            const project = p => {
                const local = spin(p.map((v, i) => v - pivot[i]), n.rotate)
                const [x, y, z] = spin(local, [pitch, -yaw, 0])
                return [cx + scale * x, cy - scale * y, z]
            }
            const faces = [], shades = [.44, .78, .57, .88, .65, 1]
            const clip = mesh?.clips?.get(n.clip)
            const tint = n.style && n.style.style !== 'none' ? n.style : null
            for (const cube of cubes.slice(0, 512)) {
                const bone = cube.group, active = tint && (tint.anchor === bone || !mesh)
                if (tint?.style === 'isolate' && !active) continue
                const channels = clip?.bones.get(bone), time = n.phase * (clip?.length || 0)
                const base = mesh?.anchors.get(bone) || zero
                const angles = sampleVector(channels?.rotation, time, zero)
                const delta = sampleVector(channels?.position, time, zero)
                const stretch = sampleVector(channels?.scale, time, [1, 1, 1])
                const points = Array.from({length: 8}, (_, j) => {
                    let point = cube.a.map((a, k) => j & (1 << k) ? cube.b[k] : a)
                    if (cube.rotation) {
                        const p = cube.pivot || base
                        point = spin(point.map((v, k) => v - p[k]), cube.rotation).map((v, k) => v + p[k])
                    }
                    const v = point.map((x, k) => (x - base[k]) * stretch[k])
                    return project(spin(v, angles).map((x, k) => x + base[k] + delta[k]))
                })
                const sides = [[0,2,6,4],[1,5,7,3],[0,4,5,1],[2,3,7,6],[0,1,3,2],[4,6,7,5]]
                for (const [index, side] of sides.entries()) {
                    const p = side.map(j => points[j])
                    faces.push({p, depth: p.reduce((d, pos) => d + pos[2], 0),
                        fill: active ? tint.color || '#ffd54f' : color[i % color.length],
                        shade: shades[index] * (tint?.style === 'dim' && !active ? .33 : 1)})
                }
            }
            for (const face of faces.sort((a, b) => a.depth - b.depth)) {
                g.beginPath()
                for (const [x, y] of face.p) g.lineTo(x, y)
                g.closePath()
                g.fillStyle = face.fill
                g.fill()
                g.fillStyle = 'rgba(0,0,0,' + (1 - face.shade) + ')'
                g.fill()
                g.strokeStyle = '#15253266'
                g.stroke()
            }
            boxes.set(id, {cx, cy, radius})
            g.strokeStyle = '#88e9d3'
            if (selected === id) g.strokeRect(cx - radius - 7, cy - radius - 7, 2 * radius + 14, 2 * radius + 14)
            g.font = '14px sans-serif'
            g.textAlign = 'center'
            g.fillStyle = '#eee'
            g.fillText(id + (mesh ? (cubes.length > 512 ? ' · 512 boxes' : '') : ' · proxy') +
                (n.clip ? ' / ' + n.clip + ' ' + Math.round(n.phase * 100) + '%' : ''), cx, H - 32, w - 4)
            if (n.annotation) {
                const [x, y] = project(mesh?.anchors.get(n.annotation.anchor) || center)
                g.strokeStyle = g.fillStyle = '#ffd54f'
                g.beginPath()
                g.moveTo(x, y - 26); g.lineTo(x, y); g.lineTo(x - 5, y - 7)
                g.moveTo(x, y); g.lineTo(x + 5, y - 7); g.stroke()
                g.fillText(n.annotation.text, cx, 16, w - 4)
            }
        }
        g.textAlign = 'left'
        g.font = '14px sans-serif'
        g.fillStyle = editor.waiting ? '#ffd54f' : '#a7d9eb'
        g.fillText((editor.waiting ? 'Ⅱ ' + (state.wait?.text || 'Waiting') : state.caption?.text || '') +
            (visible.length > 9 ? ' · first 9 nodes' : ''), 10, H - 8, W - 16)
        return boxes
    }


    function sceneWindow(editor, isCurrent) {
        const root = document.createElement('section')
        root.className = 'mcs'
        // All imported values are assigned through textContent/value, never interpolated into markup.
        root.innerHTML = `
        <style>
        .mcs{font:13px/1.35 sans-serif;max-height:76vh;overflow:auto;color:var(--color-text);padding:4px}
        .mcs .mcsHead,.mcs .mcsRow{display:flex;align-items:center;gap:5px;flex-wrap:wrap;margin:4px 0}
        .mcs .mcsHead{justify-content:space-between}
        .mcs .grid{display:grid;grid-template-columns:205px minmax(305px,1fr) 248px;gap:12px;min-width:792px}
        .mcs label{display:flex;align-items:center;gap:4px;margin:4px 0}
        .mcs label span{width:63px;flex-shrink:0;font-size:12px;color:var(--color-subtle_text)}
        .mcs input,.mcs select,.mcs textarea{min-width:0;box-sizing:border-box;background:var(--color-back);border:1px solid #74829466;
        color:inherit;height:26px;flex:1;padding:2px 5px;border-radius:3px;user-select:text}
        .mcs input[data-id=duration]{flex:0 0 75px}
        .mcs select[data-id=speed]{flex:0 0 76px}
        .mcs input[type=checkbox]{flex:0 0 auto;width:16px;accent-color:#59c3b6}
        .mcs input[type=range]{width:100%;accent-color:#59c3b6;height:20px}
        .mcs select[size]{height:98px;width:100%;line-height:1.6}
        .mcs button{padding:3px 7px;font:inherit;min-width:0;height:27px;white-space:nowrap}
        .mcs button.main{background:#077c75;color:white}
        .mcs b{display:block;margin:5px 0;color:#79c9c5;font-size:13px}
        .mcs small{display:block;color:var(--color-subtle_text);font-size:12px;line-height:1.35}
        .mcs canvas{display:block;width:100%;touch-action:none;cursor:grab;border:1px solid #8397ac44;border-radius:5px}
        .mcs [data-id=frames]{height:119px!important;font-family:monospace}
        .mcs [data-id=status]{margin-top:8px;padding:5px 8px;white-space:pre-wrap;overflow-wrap:anywhere;background:#26333e;color:#ccebf0}
        .mcs [data-id=clock]{width:84px;font-variant-numeric:tabular-nums}
        </style>
        <div class="mcsHead">
          <div class="mcsRow"><button data-id="new">New</button><button data-id="load">Open scene</button>
          <button data-id="save" class="main">Export JSON</button><button data-id="undo">Undo</button><button data-id="redo">Redo</button></div>
          <div class="mcsRow"><input data-id="scene" aria-label="Scene ID" size="18"><input data-id="duration" aria-label="Duration in ticks" type="number" min="1" max="72000" style="width:75px"> ticks
          <button data-id="settings">Apply</button></div>
        </div>
        <div class="grid">
          <div>
            <b>Nodes</b><select size="5" data-id="tree" aria-label="Nodes"></select>
            <label><span>Node ID</span><input data-id="key" placeholder="drive"></label>
            <label><span>Model</span><input data-id="model" placeholder="pack:id"></label>
            <label><span>Viewport</span><input data-id="viewport" placeholder="optional"></label>
            <label><span>Parent</span><select data-id="parent"></select></label>
            <label><span>Visible</span><input data-id="visible" type="checkbox" checked></label>
            <div class="mcsRow"><button data-id="add" class="main">Add</button>
              <button data-id="apply">Update</button><button data-id="remove">Remove</button></div>
            <b>Preview geometry</b>
            <div class="mcsRow"><button data-id="import">Model / NBT</button>
              <button data-id="active">Project</button><button data-id="clips">Clips</button></div>
            <label><span>Palette</span><input data-id="palette" type="number" value="0" min="0"></label>
            <small>Local references only. Supply the same IDs in the compiled pack.</small>
            <b>Align to sibling</b>
            <div class="mcsRow"><select data-id="other"></select><button data-align="0">X</button>
            <button data-align="1">Y</button><button data-align="2">Z</button></div>
          </div>
          <div>
            <b>Stage · approximate box preview</b>
            <canvas data-id="stage" width="600" height="354"></canvas>
            <div class="mcsRow">
              <button data-id="rewind">↶</button><button data-id="play" class="main">Play</button>
              <select data-id="speed" aria-label="Playback speed" style="max-width:76px"></select>
              <span data-id="clock"></span><span data-id="angles"></span>
            </div>
            <input data-id="seek" aria-label="Scene time" type="range" min="0" step="1">
            <b>Timeline · select a row to edit</b>
            <select data-id="frames" aria-label="Timeline" size="6"></select>
            <small>Drag on stage to key local X/Y. Import a model to see its boxes. Minecraft uses compiled viewport positions, palette and depth.</small>
          </div>
          <div>
            <b>Keyframe</b>
            <label><span>Action</span><select data-id="action"></select></label>
            <label><span>Tick</span><input data-id="tick" type="number" min="0" value="0"></label>
            <label><span>Priority</span><input data-id="priority" type="number" value="0"></label>
            <label><span>Step ID</span><input data-id="step" placeholder="optional namespace:key"></label>
            <div data-id="inputs"></div>
            <div class="mcsRow"><button data-id="insert" class="main">Insert</button>
            <button data-id="replace">Replace</button><button data-id="delete">Delete</button></div>
            <small data-id="tips"></small>
          </div>
        </div>
        <div role="status" data-id="status"></div>`
        const el = name => root.querySelector('[data-id="' + name + '"]')
        const set = (key, value) => { el(key).value = value }
        const val = key => el(key).value.trim()
        const status = (text, error = false) => {
            el('status').textContent = text
            el('status').style.color = error ? '#ffb49e' : '#ccebf0'
        }
        function options(node, pairs, value) {
            node.replaceChildren(...pairs.map(([id, title]) => new Option(title, id)))
            if (value !== undefined) node.value = value
        }
        const control = (node, name, cb) => {
            if (typeof node === 'string') node = el(node)
            node.addEventListener(name, async ev => {
                try {
                    assert(isCurrent(), 'Reopen the editor in the original project')
                    await cb(ev)
                } catch (err) { status(err.message, true) }
            })
        }
        const click = (node, cb) => control(node, 'click', cb)
        const canvas = el('stage')
        let selected = '', boxes, drag, request, last = 0, activeFrame = -1
        const props = () => nodeInfo(editor.current.models[selected])
        const title = () => (selected ? selected + ' · ' + props().model : 'Add a node or open an existing scene')
        const pick = () => { assert(selected, 'Select a node first'); return selected }
        function draw() {
            boxes = drawStage(canvas, editor, selected, drag)
            set('seek', editor.tick)
            el('clock').textContent = editor.tick.toFixed(1) + ' / ' + editor.current.duration
            const camera = editor.sample().camera
            el('angles').textContent = Math.round(camera[0]) + '° · ' + Math.round(camera[1]) + '° · ' + camera[2].toFixed(2) + '×'
            el('play').textContent = editor.waiting ? 'Continue' : editor.playing ? 'Pause' : 'Play'
        }
        function pause() {
            cancelAnimationFrame(request)
            editor.pause()
        }
        function animate(now) {
            if (!editor.playing || !root.isConnected || !isCurrent()) { pause(); return }
            // The first frame timestamp can predate an input callback in that same frame.
            const stamp = Math.max(last, now)
            editor.advance((stamp - last) / 50)
            last = stamp
            set('tick', Math.round(editor.tick))
            draw()
            if (editor.playing) request = requestAnimationFrame(animate)
        }
        function frameInputs(event = {}) {
            const area = el('inputs'), kind = val('action'), spec = actions[kind]
            area.replaceChildren()
            const selectedNode = event.target ?? selected
            const model = selectedNode && editor.current.models[selectedNode]
            const geometry = model && editor.geometry.get(nodeInfo(model).model)
            const names = Object.keys(editor.current.models)
            if (kind === 'parameter') names.unshift('')
            const c = editor.sample().camera.map(v => +v.toFixed(4))
            const vector = ['move', 'rotate', 'camera', 'overview'].includes(kind)
            const camera = ['camera', 'overview'].includes(kind)
            const defaults = {target: selected, duration: 20, color: '#FFD54F', anchor: '', style: 'tint', clip: '',
                from: camera ? c : vector ? [0, 0, 0] : kind === 'scale' ? 1 : '',
                to: camera ? [c[0] + 45, c[1], c[2]] : vector ? [0, 0, 0] : 1}
            for (const key of spec.split(' ').filter(Boolean)) {
                const label = document.createElement('label')
                const prompt = document.createElement('span')
                prompt.textContent = key
                const select = ['target', 'style'].includes(key)
                const field = document.createElement(select ? 'select' : 'input')
                field.dataset.input = key
                if (select) options(field, (key === 'style' ? styles : names).map(x => [x, x || 'Global']))
                if (key === 'clip' || key === 'anchor') {
                    const list = document.createElement('datalist')
                    list.id = 'mcs-list-' + key
                    const choices = key === 'clip' ? geometry?.clips : geometry?.anchors
                    options(list, Array.from(choices?.keys() || [], x => [x, x]))
                    field.setAttribute('list', list.id)
                    area.append(list)
                }
                if (['duration', 'value'].includes(key) || !vector && ['from', 'to'].includes(key)) {
                    field.type = 'number'; field.step = key === 'duration' ? 1 : 'any'
                }
                if (key === 'color') field.type = 'color'
                const v = event[key] ?? (Object.hasOwn(event, 'action') ? '' : defaults[key] ?? '')
                field.value = Array.isArray(v) ? v.join(', ') : v
                if (key === 'style' && !field.value) field.value = 'tint'
                if (key === 'color' && !event.color) field.value = '#FFD54F'
                if (key === 'target') control(field, 'change', () => frameInputs({...readFrame(), target: field.value}))
                label.append(prompt, field)
                area.append(label)
            }
            el('tips').textContent = camera ? 'Yaw, pitch, zoom. Values are interpolated linearly.' :
                vector ? 'Enter X, Y, Z. Menu portraits use rotation X/Y and scale. Move controls scene placement.' :
                kind === 'annotate' ? 'Use a pivot exported in a locator-enabled viewport. Supply a key and fallback text.' :
                kind === 'parameter' ? 'Use a parameter declared in the scene file.' :
                'The CLI validates model, bone, clip and viewport references against your pack.'
        }
        function readFrame() {
            const action = val('action')
            assert(val('tick') !== '', 'Enter a frame tick')
            const row = {tick: Number(val('tick')), action}
            const priority = Number(val('priority'))
            if (priority) row.priority = priority
            if (val('step')) row.step = val('step')
            for (const field of el('inputs').querySelectorAll('[data-input]')) {
                const key = field.dataset.input, value = field.value.trim()
                if (!value) continue
                const vector = ['from', 'to'].includes(key) && ['move', 'rotate', 'camera', 'overview'].includes(action)
                row[key] = vector ? value.split(/[,\s]+/).map(Number) : field.type === 'number' ? Number(value) : value
            }
            return row
        }
        function refresh(id = selected, index = -1) {
            pause()
            const doc = editor.current
            activeFrame = index
            selected = Object.hasOwn(doc.models, id) ? id : Object.keys(doc.models)[0] || ''
            set('scene', doc.id)
            set('duration', doc.duration)
            el('seek').max = doc.duration
            const tree = []
            function branch(parent, depth) {
                for (const [key, raw] of Object.entries(doc.models)) if ((nodeInfo(raw).parent || '') === parent) {
                    tree.push([key, '　'.repeat(depth) + key + (nodeInfo(raw).visible === false ? ' ◌' : '')])
                    branch(key, depth + 1)
                }
            }
            branch('', 0)
            options(el('tree'), tree, selected)
            const item = selected ? props() : {}
            options(el('parent'), [['', 'Root'], ...tree], item.parent || '')
            options(el('other'), tree.filter(([key]) => key !== selected))
            set('key', selected)
            set('model', item.model || '')
            set('viewport', item.viewport || '')
            el('visible').checked = item.visible !== false
            options(el('frames'), doc.timeline.map((row, i) => [i, row]).sort((a, b) => a[1].tick - b[1].tick)
                .map(([i, row]) => [i, String(row.tick).padStart(5, '0') + '   ' + row.action +
                    '   ' + (row.target || '') + '  ' + (row.step || row.clip || row.text || '')]), String(index))
            const row = doc.timeline[index]
            set('tick', row?.tick ?? Math.round(editor.tick))
            set('priority', row?.priority || 0)
            set('step', row?.step || '')
            if (row) set('action', row.action)
            frameInputs(row)
            el('replace').disabled = el('delete').disabled = index < 0
            el('undo').disabled = !editor.past.length
            el('redo').disabled = !editor.future.length
            status(title())
            draw()
        }
        options(el('action'), Object.keys(actions).map(k => [k, k]))
        options(el('speed'), [-2, -1, -.5, .5, 1, 2].map(v => [v, v + '×']), String(editor.rate))
        control('tree', 'change', () => refresh(val('tree')))
        control('action', 'change', () => frameInputs())
        control('frames', 'change', () => {
            const i = Number(val('frames')), row = editor.current.timeline[i]
            editor.seek(row.tick)
            refresh(row.target || selected, i)
        })
        control('seek', 'input', () => {
            pause()
            editor.seek(Number(val('seek')))
            set('tick', editor.tick)
            draw()
        })
        control('speed', 'change', () => { editor.rate = Number(val('speed')) })
        click('rewind', () => { editor.seek(0); refresh() })
        click('play', () => {
            if (editor.playing) pause()
            else {
                if (editor.tick === (editor.rate > 0 ? editor.current.duration : 0) && !editor.waiting)
                    editor.seek(editor.rate > 0 ? 0 : editor.current.duration)
                editor.play()
                last = performance.now()
                request = requestAnimationFrame(animate)
            }
            draw()
        })
        click('settings', () => {
            editor.edit(doc => { doc.id = val('scene'); doc.duration = Number(val('duration')) })
            refresh()
        })
        click('new', () => {
            editor.commit({version: 1, id: 'example:lesson', duration: 200, models: {}, timeline: []})
            editor.seek(0)
            refresh()
        })
        click('undo', () => { editor.undo(); refresh() })
        click('redo', () => { editor.redo(); refresh() })
        click('remove', () => { editor.removeNode(pick()); refresh() })
        for (const op of ['add', 'apply']) click(op, () => {
            const id = val('key'), node = {model: val('model')}
            if (op === 'apply') assert(id === pick(), 'Stable node IDs cannot be renamed. Use Add to create a node.')
            if (val('viewport')) node.viewport = val('viewport')
            if (val('parent')) node.parent = val('parent')
            if (!el('visible').checked) node.visible = false
            editor.node(id, node, op === 'apply')
            refresh(id)
        })
        for (const op of ['insert', 'replace', 'delete']) click(op, () => {
            const row = op === 'delete' ? null : readFrame()
            const index = op === 'insert' ? -1 : activeFrame
            assert(op === 'insert' || index >= 0, 'Select a keyframe')
            editor.keyframe(row, index)
            if (row) editor.seek(row.tick)
            refresh(row?.target || selected, op === 'delete' ? -1 : index < 0 ? editor.current.timeline.length - 1 : index)
        })
        for (const button of root.querySelectorAll('[data-align]')) click(button, () => {
            editor.align(pick(), val('other'), Number(button.dataset.align))
            refresh()
        })
        function point(ev) {
            const rect = canvas.getBoundingClientRect()
            return [(ev.clientX - rect.left) * canvas.width / rect.width, (ev.clientY - rect.top) * canvas.height / rect.height]
        }
        control(canvas, 'pointerdown', ev => {
            pause()
            const [x, y] = point(ev)
            const hit = [...boxes].reverse().find(([, b]) => Math.max(Math.abs(b.cx - x), Math.abs(b.cy - y)) < b.radius)
            if (!hit) return
            refresh(hit[0])
            const start = editor.sample().nodes[selected].move
            drag = {id: selected, x, y, start, move: start, pointer: ev.pointerId}
            canvas.setPointerCapture(ev.pointerId)
        })
        control(canvas, 'pointermove', ev => {
            if (!drag || drag.pointer !== ev.pointerId) return
            const [x, y] = point(ev), [a, b, c] = drag.start
            drag.move = [+(a + (x - drag.x) / 36).toFixed(3), +(b - (y - drag.y) / 36).toFixed(3), c]
            draw()
        })
        control(canvas, 'pointerup', ev => {
            if (!drag || drag.pointer !== ev.pointerId) return
            const old = drag
            drag = undefined
            if (old.move.some((v, i) => v !== old.start[i])) editor.position(old.id, old.move)
            refresh()
        })
        control(canvas, 'lostpointercapture', () => { drag = undefined; draw() })
        function openFile(type, extensions, callback) {
            pause()
            Blockbench.import({type, extensions, readtype: name => /\.nbt$/i.test(name) ? 'buffer' : 'text'}, async files => {
                if (!files?.length || !isCurrent() || !root.isConnected) return
                try {
                    const file = files[0]
                    assert((typeof file.content === 'string' ? sizeOf(file.content) : file.content.byteLength) <= 33554432,
                        'Preview file exceeds 32 MiB')
                    await callback(file)
                } catch (err) { status(err.message, true) }
            })
        }
        click('load', () => openFile('ModelCore scene v1', ['json'], file => {
            editor.load(file.content)
            refresh()
        }))
        click('save', () => {
            pause()
            assert(val('scene') === editor.current.id && +val('duration') === editor.current.duration,
                'Apply scene settings before export')
            Blockbench.export({type: 'ModelCore scene v1', extensions: ['json'],
                name: editor.current.id.split(':')[1].replace(/[^a-z0-9_-]/g, '_'), content: editor.save()})
        })
        function geometry(model, data) {
            editor.geometry.set(model, data)
            refresh()
            status(model + ' · ' + data.cubes.length + ' boxes, ' + data.anchors.size + ' anchors. Bind pose approximation.')
        }
        click('active', () => {
            pick()
            assert(Project, 'Open a model project first')
            geometry(props().model, modelGeometry(Codecs.project.compile({raw: true})))
        })
        click('import', () => {
            pick()
            const model = props().model, palette = Number(val('palette'))
            openFile('Blockbench, Bedrock or Java structure', ['bbmodel', 'json', 'nbt'], async file => {
                const data = typeof file.content === 'string' ? modelGeometry(JSON.parse(file.content))
                    : await structureGeometry(file.content, palette)
                if (isCurrent() && root.isConnected) geometry(model, data)
            })
        })
        click('clips', () => {
            pick()
            const mesh = editor.geometry.get(props().model)
            assert(mesh, 'Import geometry first')
            openFile('Bedrock animation', ['json'], file => {
                mesh.clips = animationTracks(JSON.parse(file.content))
                refresh()
                status('Preview clips · ' + [...mesh.clips.keys()].join(', '))
            })
        })
        refresh()
        return {root, close: pause}
    }
    const sceneSessions = new WeakMap(), blank = {}
    let sceneAction, timelineDialog, stage
    function openTimeline() {
        const project = Project || blank
        const editor = sceneSessions.get(project) || new SceneEditor()
        sceneSessions.set(project, editor)
        stage?.close()
        timelineDialog?.hide()
        const current = sceneWindow(editor, () => (Project || blank) === project && stage === current)
        stage = current
        timelineDialog = new Dialog({
            id: 'modelcore_scene_timeline', title: 'ModelCore · Scene timeline', width: 1040,
            lines: [stage.root], buttons: ['Close'], onConfirm: stage.close, onCancel: stage.close
        })
        timelineDialog.show()
    }


    if (typeof Plugin === 'undefined' || typeof Plugin.register !== 'function') {
        if (typeof module !== 'undefined') module.exports = {inspect, Config, SceneEditor, modelGeometry, structureGeometry, animationTracks}
        return
    }
    const sessions = new WeakMap()
    let action, dialog
    function open() {
        const project = Project
        if (!project) return
        try {
            const state = sessions.get(project) || {config: new Config()}
            sessions.set(project, state)
            const config = state.config
            const id = state.id || String(project.name || 'model').toLowerCase().replace(/[^a-z0-9_-]/g, '_').slice(0, 60) || 'model'
            const report = inspect(Codecs.project.compile({raw: true}), id)
            const row = report.models[0]
            const options = Object.fromEntries(row.nodes.map(n => [n.uuid, n.path]))
            const first = report.diagnostics.find(d => options[d.uuid])?.uuid
            const selected = first || Group.first_selected?.uuid || row.nodes[0]?.uuid
            const summary = [
                row.cubes + ' cubes, ' + row.candidateHiddenFaces + ' possible hidden faces (review only)',
                row.dynamicBones + ' animated bones, ' + row.textureBytesRGBA + ' estimated RGBA bytes',
                ...report.diagnostics.slice(0, 12).map(d => d.path + ' – ' + d.reason + '. ' + d.suggestion)
            ]
            const form = {
                summary: {type: 'textarea', label: 'Inspection', value: summary.join('\n'), readonly: true},
                model: {type: 'text', label: 'Catalog ID', value: id},
                node: {type: 'select', label: 'Bone', value: selected, options: row.nodes.length ? options : {none: '(no bones)'}},
                slot: {type: 'text', label: 'Slot (optional)', value: ''},
                tag: {type: 'text', label: 'Tag (optional)', value: ''},
                operation: {type: 'select', label: 'Action', value: 'locate', options: {
                    locate: 'Select bone', bind: 'Set slot or add tag', undo: 'Undo companion edit',
                    redo: 'Redo companion edit', load: 'Import JSON companion', save: 'Export companion (.yml)',
                    report: 'Export inspection (.json)'
                }},
                preview: {type: 'textarea', label: 'Companion', readonly: true, value: config.save().slice(0, 2048)}
            }
            dialog = new Dialog({
                id: 'modelcore_scene_inspector', title: 'ModelCore Scenes', form,
                onConfirm(values) {
                    try {
                        assert(project === Project, 'Reopen the inspector for the current project')
                        state.id = word(values.model.trim(), true)
                        const op = values.operation
                        if (op === 'locate') {
                            const bone = Group.all.find(g => g.uuid === values.node)
                            assert(bone, 'Select an existing bone')
                            bone.select()
                            bone.showInOutliner?.()
                        } else if (op === 'bind') {
                            const fresh = inspect(Codecs.project.compile({raw: true}), state.id)
                            const path = fresh.models[0].nodes.find(n => n.uuid === values.node)?.path
                            assert(path && path === options[values.node], 'Bone changed. Reopen the inspector')
                            config.bind(fresh, state.id, path, values.slot.trim(), values.tag.trim())
                            Blockbench.showQuickMessage('Companion updated. Export to keep your changes.')
                        } else if (op === 'undo') config.undo()
                        else if (op === 'redo') config.redo()
                        else if (op === 'load') {
                            Blockbench.import({type: 'ModelCore JSON companion', extensions: ['json', 'yml'], readtype: 'text'}, files => {
                                if (!files?.length || project !== Project) return
                                try { config.load(files[0].content); Blockbench.showQuickMessage('Companion loaded') }
                                catch (error) { Blockbench.showQuickMessage(error.message) }
                            })
                        } else if (op === 'save') {
                            Blockbench.export({type: 'ModelCore companion', extensions: ['yml'],
                                name: 'templates.modelcore', content: config.save()})
                        } else if (op === 'report') {
                            const current = inspect(Codecs.project.compile({raw: true}), state.id)
                            Blockbench.export({type: 'ModelCore report', extensions: ['json'],
                                name: state.id + '.inspection', content: JSON.stringify(current, null, 2)})
                        }
                    } catch (error) { Blockbench.showQuickMessage(error.message); return false }
                }
            })
            dialog.show()
        } catch (error) { Blockbench.showQuickMessage(error.message) }
    }
    Plugin.register('modelcore_scene', {
        title: 'ModelCore Scenes', author: 'ModelCore', icon: 'view_in_ar',
        description: 'Inspect models, edit scene timelines and export ModelCore JSON without changing the source.',
        variant: 'both', version: '0.2.0', min_version: '4.10.0',
        onload() {
            sceneAction = new Action('modelcore_scene_timeline', {
                name: 'ModelCore Scene Timeline', icon: 'timeline', category: 'tools', click: openTimeline
            })
            MenuBar.addAction(sceneAction, 'tools')
            action = new Action('modelcore_scene_inspector', {
                name: 'ModelCore Scenes', icon: 'view_in_ar', category: 'tools',
                condition: () => !!Project, click: open
            })
            MenuBar.addAction(action, 'tools')
        },
        onunload() {
            stage?.close()
            timelineDialog?.hide()
            sceneAction?.delete()
            stage = timelineDialog = sceneAction = undefined
            dialog?.hide()
            action?.delete()
        }
    })
})()
