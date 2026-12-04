process.env.NODE_ENV = 'production'
const assert = require('node:assert/strict'),
  fs = require('node:fs'),
  path = require('node:path'),
  vm = require('node:vm')
const compiler = require('../node_modules/vue-template-compiler')
const source = fs.readFileSync(path.join(__dirname, '../src/views/product/index.vue'), 'utf8')
const template = compiler.parseComponent(source).template.content
const compiled = compiler.compile(template)
assert.deepEqual(compiled.errors, [], 'product template must compile without malformed labels')
const ts = require('../node_modules/typescript')
let script = compiler.parseComponent(source).script.content
script = ts.transpileModule(script, {
  compilerOptions: {
    module: ts.ModuleKind.CommonJS,
    target: ts.ScriptTarget.ES2018,
    experimentalDecorators: true
  }
}).outputText
const calls = []
const api = new Proxy(
  {},
  {
    get: (_, name) =>
      name === 'getProductPage'
        ? params => {
            calls.push(params)
            return Promise.resolve({ data: { code: 1, data: { records: [], total: 0 } } })
          }
        : () => Promise.resolve({ data: { code: 1, data: [] } })
  }
)
const ctx = {
  exports: {},
  require: name =>
    name === 'vue-property-decorator'
      ? require('../node_modules/vue-property-decorator')
      : name.includes('modules/user')
      ? { UserModule: { roles: ['ADMIN'] } }
      : name.includes('/utils/role')
      ? { isAdminRole: () => true }
      : name.includes('/api/')
      ? api
      : { default: {} }
}
vm.runInNewContext(script, ctx)
const Component = ctx.exports.default
const options = Component.options
options.render = new Function(compiled.render)
options.staticRenderFns = compiled.staticRenderFns.map(s => new Function(s))
const instance = new Component({ mocks: {} })
instance.$message = { error: () => {} }
instance.input = 'phone'
const tree = instance._render()
const nodes = []
const visit = n => {
  if (!n) return
  nodes.push(n)
  ;(n.children || []).forEach(visit)
  if (n.componentOptions) (n.componentOptions.children || []).forEach(visit)
}
visit(tree)
const input = nodes.find(
  n => (n.componentOptions && n.componentOptions.tag === 'el-input') || n.tag === 'el-input'
)
assert.ok(input, 'production render must contain usable product name input')
assert.equal(input.data.model.value, 'phone')
input.data.model.callback('case')
assert.equal(instance.input, 'case')
const initialCalls = calls.length
input.data.nativeOn.keyup({ type: 'keyup', key: 'Enter', keyCode: 13, target: {}, currentTarget: {} })
assert.equal(calls.length, initialCalls + 1)
assert.equal(calls.at(-1).name, 'case')
const query = nodes.find(n => n.data && n.data.staticClass === 'normal-btn continue')
query.data.on.click()
assert.equal(calls.length, initialCalls + 2)
assert.equal(calls.at(-1).name, 'case')
instance.input = ''
input.data.on.clear()
assert.equal(calls.length, initialCalls + 3)
Promise.resolve().then(() => {
  assert.ok(calls.some(p => p.name === 'case'))
  assert.equal(calls.at(-1).name, undefined)
  console.log('PASS production product render: visible input, input/Enter/search/clear handlers')
})
