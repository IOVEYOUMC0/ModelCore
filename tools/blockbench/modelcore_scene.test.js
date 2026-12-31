// Run after building modelcore-cli:jar. No editor, server or client is required.
const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const os = require('node:os')
const path = require('node:path')
const vm = require('node:vm')
const {execFileSync} = require('node:child_process')
const {inspect, Config} = require('./modelcore_scene')
const root = path.resolve(__dirname, '../..')
const bytes = fs.readFileSync(path.join(root, 'tests/fixtures/v3/examples/manta.bbmodel'))
const source = JSON.parse(bytes)

test('5.x outline references, exact contact hints and actionable diagnostics', () => {
    const doc = {
        groups: [{uuid: 'a', name: 'actor'}, {uuid: 'b', name: 'hub'}, {uuid: 'c', name: 'hub'}],
        outliner: [{uuid: 'a', children: ['p','q',{uuid:'b'},{uuid:'c'}]}],
        animations: [{name: 'rotate', animators: {b: {keyframes: [1]}, unknown: {keyframes: [2]}}}],
        elements: [{uuid:'p', from:[0,0,0], to:[1,1,1]}, {uuid:'q', from:[1,0,0], to:[2,1,1]}]
    }
    const report = inspect(doc, 'actor')
    assert.equal(report.models[0].candidateHiddenFaces, 2)
    assert.equal(report.models[0].dynamicBones, 1)
    assert.equal(report.diagnostics.length, 2)
    assert.equal(report.diagnostics[0].path, '/actor/hub')
    assert.throws(() => new Config().bind(report, 'actor', '/actor/hub', 'x', 'group'))
    doc.elements[1].rotation = [0, 45, 0]
    assert.equal(inspect(doc, 'actor').models[0].candidateHiddenFaces, 0)
})

test('offline companion edits preserve unknown fields, model and undo history', () => {
    const report = inspect(source, 'manta')
    const config = new Config()
    config.load(JSON.stringify({unknown: {custom: 3}, roles:{manta:{slots:{main:{scale: 0.7}}}}}))
    const before = config.save()
    config.bind(report, 'manta', '/body', 'main', 'hull')
    config.bind(report, 'manta', '/body', '', 'hull')
    const after = config.save()
    assert.equal(JSON.parse(after).unknown.custom, 3)
    assert.equal(JSON.parse(after).roles.manta.slots.main.scale, 0.7)
    assert.deepEqual(JSON.parse(after)['component-tags'].manta.hull, ['/body'])
    config.undo()
    config.undo()
    assert.equal(config.save(), before)
    config.redo()
    assert.equal(config.save(), after)
    assert.throws(() => config.bind(report, 'manta', '/body', '__proto__', ''))
    assert.deepEqual(source, JSON.parse(bytes))
})

test('the editor action registers, selects, edits, exports, reimports and releases without changing the model', () => {
    let plugin, action, dialog, output, selected, removed, hidden
    const context = {
        Plugin: {register(id, config) { assert.equal(id, 'modelcore_scene'); plugin = config }},
        Project: {name: 'manta'},
        Codecs: {project: {compile({raw}) {assert.equal(raw,true); return source}}},
        MenuBar: {addAction(value, where) {assert.equal(where,'tools'); action=value}},
        Action: class { constructor(id, opts) {this.click = opts.click} delete() {removed = true} },
        Dialog: class { constructor(config) {this.cfg=config} show() {dialog=this.cfg} hide(){hidden=true} },
        Group: {all: [{uuid:source.outliner[0].uuid, select(){selected=true}}]},
        Blockbench: {
            showQuickMessage(value) {assert.match(value, /Companion (updated|loaded)/)},
            export(data) {output=data.content},
            import(opts, callback) {callback([{content:output}])}
        }
    }
    vm.runInNewContext(fs.readFileSync(path.join(__dirname,'modelcore_scene.js'),'utf8'), context)
    plugin.onload()
    const invoke = operation => {
        action.click()
        dialog.onConfirm({operation, model:'manta', node:source.outliner[0].uuid, slot:'main', tag:'hull'})
    }
    invoke('locate')
    assert.equal(selected, true)
    invoke('bind')
    invoke('save')
    assert.equal(JSON.parse(output).roles.manta.slots.main.point, '/body')
    invoke('undo')
    invoke('load')
    invoke('save')
    assert.deepEqual(JSON.parse(output)['component-tags'].manta.hull, ['/body'])
    plugin.onunload()
    assert.ok(removed && hidden)
    assert.deepEqual(source, JSON.parse(bytes))
})

test('real CLI and plugin agree on the fixture, exported companion builds in a clean directory', () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(),'modelcore-editor-'))
    const jar = path.join(root, 'cli/build/libs/ModelCore-CLI.jar')
    const cli = (...args) => JSON.parse(execFileSync('java',['-jar',jar,...args], {cwd:dir,encoding:'utf8'}))
    fs.mkdirSync(path.join(dir,'blueprints'))
    const file = path.join(dir, 'blueprints/manta.bbmodel')
    fs.writeFileSync(file,bytes)
    fs.writeFileSync(path.join(dir,'blueprints/manta.ui.json'),JSON.stringify({animation:'idle'}))
    const report = inspect(source,'manta')
    const checked = cli('inspect').models[0]
    for (const metric of ['key','id','cubes','bones','textureBytesRGBA','clips']) {
        assert.deepEqual(report.models[0][metric], checked[metric], metric)
    }
    const config = new Config()
    config.bind(report,'manta','/body','main','hull')
    const imported = new Config()
    imported.load(config.save())
    assert.equal(config.save(),imported.save())
    fs.writeFileSync(path.join(dir,'templates.yml'),imported.save())
    const roles = cli('roles')
    assert.equal(roles.ready,1)
    assert.equal(roles.models[0].behavior.slots.main,'bone:body')
    assert.equal(cli('build-pack','--output','out').ok,true)
    assert.ok(fs.existsSync(path.join(dir,'out','ModelCore.zip')))
    assert.deepEqual(fs.readFileSync(file),bytes)
})

const {SceneEditor, modelGeometry, structureGeometry, animationTracks} = require('./modelcore_scene')
const tutorial = name => fs.readFileSync(path.join(root,'examples/tutorial/scenes',name+'.json'),'utf8')

test('empty editor to two independent models, stable scene v1 and runtime CLI', () => {
    const source = JSON.parse(tutorial('paired'))
    const draft = new SceneEditor()
    draft.edit(d => { d.id = source.id; d.duration = 80 })
    draft.node('drive', {model: 'workshop:crusher', viewport: 'left'})
    draft.node('output', {model: 'local:crusher', viewport: 'meter'})
    for (const row of source.timeline) draft.keyframe(row)
    assert.deepEqual(JSON.parse(draft.save()), source)
    const reopened = new SceneEditor()
    reopened.load(draft.save())
    assert.equal(reopened.save(), draft.save())
    for (const time of [0, 8, 16, 24, 32, 40, 41, 80]) {
        const state = reopened.sample(time)
        assert.deepEqual(state.nodes, draft.sample(time).nodes)
        assert.deepEqual(state.camera, draft.sample(time).camera)
        assert.equal(state.nodes.drive.phase, time / 80)
        assert.equal(state.nodes.output.phase, 1 - time / 80)
        assert.equal(state.nodes.drive.style?.anchor, time >= 8 ? 'gear' : undefined)
        assert.equal(state.nodes.output.annotation?.anchor, time >= 16 ? 'gear' : undefined)
    }
    reopened.play(.5)
    assert.equal(reopened.advance(100).tick, 40)
    assert.equal(reopened.waiting, true)
    reopened.play(2)
    assert.equal(reopened.advance(20).tick, 80)
    reopened.play(-1)
    assert.equal(reopened.advance(80).tick, 40)
    assert.equal(reopened.waiting, true)
    reopened.seek(12)
    assert.equal(reopened.waiting, false)
    assert.equal(reopened.advance(10).tick, 12)
    const jar = path.join(root, 'cli/build/libs/ModelCore-CLI.jar')
    const cli = JSON.parse(execFileSync('java', ['-jar',jar,'scene','--file',
        path.join(root,'examples/tutorial/scenes/paired.json')], {cwd:root,encoding:'utf8'}))
    assert.equal(cli.models, 2)
    assert.deepEqual(cli.waits,[40])
})

test('scene editing is atomic across cycles, invalid frames and unknown version or field', () => {
    const s = new SceneEditor()
    s.load(tutorial('paired'))
    const before = s.save()
    for (const bad of [before.replace('"version": 1','"version": 2'),before.replace('"version": 1','"version": 1,"version":1'),
        before.replace('"duration": 80','"duration": -1'),before.replace('"action": "play"','"unknown": true, "action":"play"'),
        before.replace('"visible":false','"visible":false').replace('"clip": "working"', '"clip":""'),
        before.replace('"action": "camera"', '"action":"execute"')]) {
        assert.throws(() => s.load(bad))
        assert.equal(s.save(),before)
    }
    assert.throws(() => s.node('drive',{model:'a',parent:'drive'},true),/cycle/)
    assert.throws(() => s.node('__proto__','xx'))
    assert.throws(() => s.removeNode('drive'), /timeline\[0\].+drive/)
    assert.throws(() => s.keyframe({tick:40,action:'wait_for_input'}),/one wait/)
    assert.throws(() => s.keyframe({tick:70,action:'move',target:'output',duration:20,to:[1,2,3]}),/duration/)
    assert.equal(s.save(),before)
    s.position('drive',[2,4,-1])
    s.position('drive',[4,3,0])
    assert.equal(s.current.timeline.length,8)
    s.align('output','drive',0)
    assert.deepEqual(s.sample().nodes.output.move,[4,0,0])
    s.undo()
    assert.deepEqual(s.sample().nodes.output.move,[0,0,0])
    s.redo()
    assert.deepEqual(s.sample().nodes.output.move,[4,0,0])
})

test('Java scene semantics for numeric cues, priority and supplied examples', () => {
    for (const name of ['press','kitchen']) {
        const s = new SceneEditor()
        s.load(tutorial(name))
        assert.deepEqual(JSON.parse(s.save()),JSON.parse(tutorial(name)))
        s.play()
        assert.equal(s.advance(180).tick,160)
        const pose=s.seek(100)
        s.seek(60)
        assert.deepEqual(s.seek(100).nodes,pose.nodes)
    }
    const s = new SceneEditor()
    s.node('a','item')
    const rotate = (tick, priority, end) => s.keyframe({tick,action:'rotate',target:'a',to:[0,end,0],duration:10,priority})
    rotate(0,0,20); rotate(5,1,25); rotate(5,1,35); rotate(7,0,10)
    assert.deepEqual(s.sample(10).nodes.a.rotate,[0,17.5,0])
    s.keyframe({action:'hide',target:'a',tick:12})
    assert.equal(s.sample(14).nodes.a.visible,false)
    s.edit(d => {d.parameters={x:{min:0,max:1}}})
    s.keyframe({tick:0,action:'parameter',key:'x',value:.5})
    assert.equal(s.sample(0).parameter('a','x'),.5)
    assert.throws(()=>s.keyframe({tick:0,action:'parameter',key:'x',value:2}))
})

test('preview imports reference geometry and bounded structure NBT without touching a model', async () => {
    const workshop = path.join(root,'examples/machine-plugin/src/main/resources/modelcore/models')
    const geo = JSON.parse(fs.readFileSync(path.join(workshop,'crusher.geo.json')))
    const before = JSON.stringify(geo)
    const model = modelGeometry(geo)
    assert.equal(model.cubes.length,25)
    assert.deepEqual(model.anchors.get('tooth'),[-2,13.4,-4])
    assert.deepEqual(model.cubes.find(c => c.rotation).rotation,[0,0,45])
    const clips = animationTracks(JSON.parse(fs.readFileSync(path.join(workshop,'crusher.animation.json'))))
    assert.equal(clips.get('working').bones.get('gear').rotation.length,5)
    assert.equal(JSON.stringify(geo),before)
    assert.ok(modelGeometry(source).cubes.length)
    const str = s => [0,s.length,...Buffer.from(s)], int = n => [0,0,0,n]
    const position = (key,x) => [9,...str(key),3,...int(3),...int(x),...int(x),...int(x)]
    const nbt = Buffer.from([10,0,0,...position('size',1),9,...str('palette'),10,...int(1),
        8,...str('Name'),...str('minecraft:stone'),0,9,...str('blocks'),10,...int(1),
        ...position('pos',0),3,...str('state'),...int(0),0,0])
    for (const input of [nbt,require('node:zlib').gzipSync(nbt)]) {
        assert.equal((await structureGeometry(input)).cubes[0].block,'minecraft:stone')
    }
    await assert.rejects(structureGeometry(nbt,1))
    await assert.rejects(structureGeometry(nbt.subarray(0,-1)))
    await assert.rejects(structureGeometry(Buffer.alloc(8388609)))
})
