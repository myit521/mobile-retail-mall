const assert = require('node:assert/strict'),
  fs = require('node:fs'),
  path = require('node:path'),
  vm = require('node:vm'),
  { test } = require('node:test')
const deps = path.resolve(__dirname, '../../project-sky-admin-vue-ts/node_modules')
const { JSDOM } = require(path.join(deps, 'jsdom'))
const dom = new JSDOM('<!doctype html><html><body></body></html>')
global.window = dom.window
global.document = dom.window.document
global.navigator = dom.window.navigator
const Vue = require(path.join(deps, 'vue/dist/vue.common.js')),
  compiler = require(path.join(deps, 'vue-template-compiler'))
const RuntimeVue = require(path.join(deps, 'vue'))
RuntimeVue.config.productionTip = false
RuntimeVue.config.devtools = false
Vue.config.productionTip = false
Vue.config.devtools = false
Vue.config.ignoredElements = [/^view$/, /^text$/, /^image$/, /^scroll-view$/]
const stub = { render: h => h('div') }
function load(file, rows) {
  const full = path.join(__dirname, '..', file),
    source = fs.readFileSync(full, 'utf8'),
    parsed = compiler.parseComponent(source)
  let script = parsed.script.src
    ? fs.readFileSync(path.resolve(path.dirname(full), parsed.script.src), 'utf8')
    : parsed.script.content
  script = script
    .replace(/^import\s+[\s\S]*?\s+from\s+['"][^'"]+['"][^\n]*/gm, '')
    .replace('export default', 'module.exports =')
  const ctx = {
    module: { exports: {} },
    mapState: names => Object.fromEntries(names.map(n => [n, () => (n === 'orderListData' ? rows : [])])),
    mapMutations: () => ({}),
    ProductDetail: stub,
    OrderRemark: stub,
    Status: stub,
    OrderDetail: stub,
    StoreInfo: stub,
    OrderInfo: stub
  }
  vm.runInNewContext(script, ctx)
  const definition = ctx.module.exports,
    compiled = compiler.compile(parsed.template.content)
  assert.deepEqual(compiled.errors, [])
  return {
    ...definition,
    render: new Function(compiled.render),
    staticRenderFns: compiled.staticRenderFns.map(s => new Function(s))
  }
}
for (const kind of ['order', 'details'])
  test(kind + ' parent owns rendered expansion and collapse', async () => {
    const warnings = []
    Vue.config.warnHandler = msg => warnings.push(msg)
    const count = kind === 'order' ? 4 : 3,
      collapsed = count - 1,
      rows = Array.from({ length: count }, (_, i) => ({
        id: i + 1,
        name: 'row ' + (i + 1),
        number: 1,
        amount: 1,
        image: 'item.png',
        skuId: i + 10,
        specInfo: 'spec ' + i
      }))
    const parent = load('pages/' + kind + '/index.vue', rows),
      child = load(
        kind === 'order'
          ? 'pages/order/components/dishDetail.vue'
          : 'pages/details/components/orderDetail.vue',
        rows
      )
    parent.components[kind === 'order' ? 'ProductDetail' : 'OrderDetail'] = child
    parent.components['uni-nav-bar'] = stub
    parent.components['uni-popup'] = stub
    const instance = new Vue(parent)
    if (kind === 'order') instance.preview = { items: rows }
    else instance.orderDetailsData = { orderDetailList: rows, amount: count }
    instance.$mount()
    document.body.appendChild(instance.$el)
    await Vue.nextTick()
    assert.equal(instance.$el.querySelectorAll('.type_item').length, collapsed)
    assert.ok(!instance.$el.textContent.includes('row ' + count))
    instance.$el
      .querySelector('.toggle_more')
      .dispatchEvent(new window.MouseEvent('click', { bubbles: true }))
    await Vue.nextTick()
    assert.equal(instance.showDisplay, true)
    assert.equal(instance.$el.querySelectorAll('.type_item').length, count)
    assert.ok(instance.$el.textContent.includes('row ' + count))
    instance.$el
      .querySelector('.toggle_more')
      .dispatchEvent(new window.MouseEvent('click', { bubbles: true }))
    await Vue.nextTick()
    assert.equal(instance.showDisplay, false)
    assert.equal(instance.$el.querySelectorAll('.type_item').length, collapsed)
    assert.deepEqual(
      warnings.filter(msg => /mutating a prop/i.test(msg)),
      []
    )
    instance.$destroy()
    instance.$el.remove()
    Vue.config.warnHandler = null
  })
