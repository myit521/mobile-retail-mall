const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const { test } = require('node:test')
const json = value => JSON.parse(JSON.stringify(value))
function page(dependencies = {}, file = 'pages/index/index.js') {
  let source = fs.readFileSync(path.join(__dirname, '..', file), 'utf8')
  if (file.endsWith('.vue')) source = source.match(/<script>([\s\S]*?)<\/script>/)[1]
  source = source.replace(/^import\s+[\s\S]*?\s+from\s+['"][^'"]+['"][^\n]*/gm, '').replace('export default', 'module.exports =')
  const context = { module: { exports: {} }, mapState: () => ({}), mapMutations: () => ({}), navBar: {}, Phone: {}, popMask: {}, popCart: {}, ProductDetail: {}, Status: {}, OrderDetail: {}, StoreInfo: {}, OrderInfo: {}, Empty: {}, HeadInfo: {}, OrderList: {}, OrderRemark: {}, uni: { showToast() {} }, ...dependencies }
  vm.runInNewContext(source, context)
  const definition = context.module.exports
  const instance = { ...definition, ...(definition.data ? definition.data() : {}), ...definition.methods }
  for (const [name, getter] of Object.entries(definition.computed || {})) if (typeof getter === 'function') Object.defineProperty(instance, name, { get: () => getter.call(instance) })
  return instance
}
const product = () => ({ id: 7, name: '手机', stock: 20, requiresSkuChoice: true, skus: [
  { id: 70, label: '默认规格', price: '1.00', stock: 10, enabled: 0, isDefault: 1 },
  { id: 71, label: '黑色 / 128GB', price: '99.90', stock: 3, enabled: 1, isDefault: 0 },
  { id: 72, label: '白色 / 256GB', price: '129.90', stock: 7, enabled: 1, isDefault: 0 }
] })
function shop(deps = {}) {
  const instance = page({ newAddShoppingCartAdd: async () => ({ code: 0 }), ...deps })
  instance.orderListData = () => []
  instance.getTableOrderDishListes = async () => {}
  instance.getDishListDataes = async () => {}
  return instance
}
test('selected SKU controls real payload, exact price and stock and clears across products', async () => {
  const requests = []
  const instance = shop({ newAddShoppingCartAdd: async params => { requests.push(json(params)); return { code: 0 } } })
  const item = product()
  instance.openSkuSelection(item)
  assert.equal(instance.selectedSkuId, null)
  instance.selectSku(72)
  assert.equal(instance.selectedSku.price, '129.90')
  assert.equal(instance.selectedSku.stock, 7)
  await instance.addDishAction(item, '普通')
  assert.deepEqual(requests, [{ productId: 7, skuId: 72 }])
  instance.selectSku(71)
  assert.equal(instance.selectedSku.price, '99.90')
  assert.equal(instance.selectedSku.stock, 3)
  instance.openSkuSelection({ id: 8, requiresSkuChoice: true, skus: [] })
  assert.equal(instance.selectedSkuId, null)
  assert.equal(instance.selectedSku, null)
})
test('default-only catalog auto-selects server identity and variant without choice only opens modal', async () => {
  const requests = []
  const instance = shop({ newAddShoppingCartAdd: async p => { requests.push(json(p)); return { code: 0 } } })
  const single = { id: 8, requiresSkuChoice: false, skus: [{ id: 81, isDefault: 1, enabled: 1, stock: 2, price: '9.00' }] }
  instance.openSkuSelection(single)
  assert.equal(instance.selectedSkuId, 81)
  instance.closeMoreNorm()
  await instance.addDishAction(single, '普通')
  await instance.addDishAction(product(), '普通')
  assert.equal(instance.openMoreNormPop, true)
  assert.equal(instance.selectedSkuId, null)
  assert.deepEqual(requests, [{ productId: 8, skuId: 81 }])
})
test('disabled, empty and retained default choices cannot purchase even with positive product total', async () => {
  const requests = []
  const instance = shop({ newAddShoppingCartAdd: async p => { requests.push(p); return { code: 0 } } })
  const item = product()
  item.skus[1].enabled = 0
  item.skus[2].stock = 0
  instance.openSkuSelection(item)
  for (const id of [70, 71, 72, 999]) {
    instance.selectSku(id)
    assert.equal(instance.selectedSkuId, null)
    instance.selectedSkuId = id
    await instance.addDishAction(item, '普通')
    instance.selectedSkuId = null
  }
  assert.equal(requests.length, 0)
})
test('cart mutations use row SKU and multi-SKU decrement opens cart without mutation', async () => {
  const requests = []
  const instance = shop({
    newAddShoppingCartAdd: async p => { requests.push(['add', json(p)]); return { code: 0 } },
    newShoppingCartSub: async p => { requests.push(['sub', json(p)]); return { code: 0 } }
  })
  instance.openSkuSelection(product())
  instance.selectSku(72)
  const row = { id: 101, productId: 7, skuId: 71, specInfo: '黑色 / 128GB', number: 2, currentStock: 3, purchasable: true }
  await instance.addDishAction(row, '购物车')
  await instance.redDishAction(row, '购物车')
  instance.orderListData = () => [row, { ...row, id: 102, skuId: 72 }]
  await instance.redDishAction(product(), '普通')
  assert.equal(instance.openOrderCartList, true)
  assert.deepEqual(requests, [['add', { productId: 7, skuId: 71, cartId: 101 }], ['sub', { productId: 7, skuId: 71, cartId: 101 }]])
})
test('close/reopen resets choice and an old active choice cannot buy a different product', async () => {
  let calls = 0
  const instance = shop({ newAddShoppingCartAdd: async () => { calls++; return { code: 0 } } })
  instance.openSkuSelection(product())
  instance.selectSku(71)
  instance.closeMoreNorm()
  assert.equal(instance.selectedSkuId, null)
  instance.openSkuSelection(product())
  assert.equal(instance.selectedSkuId, null)
  instance.selectSku(71)
  await instance.addDishAction({ ...product(), id: 8 }, '普通')
  assert.equal(calls, 0)
  assert.equal(instance.moreNormDishdata.id, 8)
})
test('catalog ignores out-of-order results and retains same-product choice only while available', async () => {
  const pending = []
  const instance = page({ getProductListByCategoryId: () => new Promise(resolve => pending.push(resolve)) })
  instance.orderListData = () => []
  instance.openSkuSelection(product())
  instance.selectSku(72)
  const old = instance.getDishListDataes({ id: 1 }, 0)
  const fresh = instance.getDishListDataes({ id: 2 }, 1)
  pending[1]({ code: 1, data: [product()] })
  await fresh
  assert.equal(instance.selectedSkuId, 72)
  pending[0]({ code: 1, data: [{ ...product(), id: 8 }] })
  await old
  assert.equal(instance.typeIndex, 1)
  assert.equal(instance.moreNormDishdata.id, 7)
  assert.equal(instance.selectedSkuId, 72)
  const refresh = instance.getDishListDataes({ id: 2 }, 1)
  const changed = product(); changed.skus[2].stock = 0
  pending[2]({ code: 1, data: [changed] })
  await refresh
  assert.equal(instance.selectedSkuId, null)
  const gone = instance.getDishListDataes({ id: 2 }, 1)
  pending[3]({ code: 1, data: [] })
  await gone
  assert.equal(instance.moreNormDishdata, null)
  assert.equal(instance.openMoreNormPop, false)
})
test('product cards quote lowest enabled purchasable SKU and mark differing variant prices', () => {
  const instance = shop()
  const item = product()
  assert.equal(instance.productPrice(item), '99.90起')
  item.skus[2].price = '99.90'
  assert.equal(instance.productPrice(item), '99.90')
  assert.equal(instance.productStock(item), 10)
  item.skus[1].enabled = 0
  assert.equal(instance.productStock(item), 7)
})
// Execute the actual Vue render functions so display assertions cover the bindings.
const Vue = require('../../project-sky-admin-vue-ts/node_modules/vue')
const compiler = require('../../project-sky-admin-vue-ts/node_modules/vue-template-compiler')
function rendered(file, props, state = {}, dependencies = {}) {
  const source = fs.readFileSync(path.join(__dirname, '..', file), 'utf8')
  const definition = page(dependencies, file)
  const compiled = compiler.compileToFunctions(compiler.parseComponent(source).template.content)
  const component = new Vue({ props: definition.props, propsData: props, computed: definition.computed, methods: definition.methods, data: () => state, ...compiled })
  const vnode = component._render()
  const texts = []
  function walk(v) { if (!v) return; if (v.text) texts.push(v.text); (v.children || []).forEach(walk) }
  walk(vnode)
  return { text: texts.join(' '), component }
}
test('SKU modal renders full choice labels and selected exact price/stock; emits selected ID', () => {
  const item = product()
  const { text, component } = rendered('pages/index/components/popMask.vue', { moreNormDishdata: item, selectedSkuId: 72, selectedSku: item.skus[2] })
  assert.ok(text.includes('白色 / 256GB'))
  assert.ok(text.includes('129.90'))
  assert.match(text, /库存[：:]\s*7/)
  assert.ok(!text.includes('默认规格'))
  let selected
  component.$on('selectSku', id => { selected = id })
  component.selectSku(71)
  assert.equal(selected, 71)
})
test('checkout preserves selected IDs, server SKU snapshot and duplicate submit guard', async () => {
  const calls = []
  let finish
  const instance = page({
    previewOrder: async p => { assert.deepEqual(json(p), { cartIds: [101] }); return { code: 1, data: { items: [{ id: 101, skuId: 71, name: '手机', specInfo: '黑色 / 128GB', amount: '99.90', number: 2 }], totalCount: 2, amount: '199.80' } } },
    submitOrderSubmit: p => { calls.push(json(p)); return new Promise(resolve => { finish = resolve }) },
    uni: { showToast() {}, redirectTo() {} }
  }, 'pages/order/index.js')
  instance.checkoutCartIds = () => [101]
  instance.setCheckoutCartIds = () => {}
  await instance.loadPreview()
  assert.equal(instance.orderDataes[0].skuId, 71)
  assert.equal(instance.orderDataes[0].specInfo, '黑色 / 128GB')
  assert.equal(instance.orderDataes[0].amount, '99.90')
  const previewText = rendered('pages/order/components/dishDetail.vue', { orderDataes: json(instance.orderDataes), orderListDataes: json(instance.orderDataes), orderDishPrice: 199.8 }, { shopInfo: {} }).text
  assert.ok(previewText.includes('黑色 / 128GB'))
  assert.ok(previewText.includes('99.90'))
  assert.ok(previewText.includes('199.80'))
  const first = instance.submitOrder()
  const second = instance.submitOrder()
  assert.deepEqual(calls, [{ cartIds: [101], amount: '199.80', payMethod: 1, remark: '' }])
  finish({ code: 1, data: { id: 99 } })
  await Promise.all([first, second])
  assert.equal(instance.submitted, true)
})
test('historical order and cart display server saved labels and amounts', () => {
  const snapshot = { id: 101, skuId: 71, name: '旧名称', specInfo: '黑色 / 128GB', amount: '99.90', number: 2, purchasable: true }
  const history = rendered('pages/details/components/orderDetail.vue', { orderDataes: [snapshot], orderDetailsData: { orderDetailList: [snapshot], amount: '199.80' } }).text
  assert.ok(history.includes('旧名称'))
  assert.ok(history.includes('黑色 / 128GB'))
  assert.ok(history.includes('99.90'))
  const cart = rendered('pages/index/components/popCart.vue', { orderAndUserInfo: [{ nickName: '手机', dishList: [snapshot] }], selectedCartIds: [101], openOrderCartList: true }).text
  assert.ok(cart.includes('黑色 / 128GB'))
  assert.ok(cart.includes('99.90'))
})


test('history list renders saved SKU label and price without current catalog substitution', () => {
  const snapshot = { name: '旧名称', specInfo: '历史黑色 / 128GB', amount: '99.90', number: 2 }
  const { text } = rendered('pages/historyOrder/historyOrder.vue', {}, {
    ...page({ getOrderPage() {} }, 'pages/historyOrder/historyOrder.vue').data(),
    recentOrdersList: [{ id: 99, status: 5, amount: 199.8, orderDetailList: [snapshot] }]
  }, { getOrderPage() {}, statusWord: () => '已完成', getOvertime: () => 0 })
  assert.ok(text.includes('历史黑色 / 128GB'))
  assert.ok(text.includes('99.90'))
  assert.ok(text.includes('199.80'))
})

test('actual parent template forwards cart/detail events as a row plus origin and modal ID', async () => {
  const requests = []
  const definition = page({
    newAddShoppingCartAdd: async p => { requests.push(['add', json(p)]); return { code: 0 } },
    newShoppingCartSub: async p => { requests.push(['sub', json(p)]); return { code: 0 } }
  })
  const template = compiler.parseComponent(fs.readFileSync(path.join(__dirname, '../pages/index/index.vue'), 'utf8')).template.content
  const component = new Vue({ data: definition.data, computed: { ...definition.computed, ht: () => 0 }, methods: { ...definition.methods, orderListData: () => [], lodding: () => false }, ...compiler.compileToFunctions(template) })
  component.openSkuSelection(product())
  function find(v, tag) { if (v.tag === tag) return v; for (const child of v.children || []) { const result = find(child, tag); if (result) return result } }
  const vnode = component._render()
  find(vnode, 'popMask').data.on.selectSku(72)
  assert.equal(component.selectedSkuId, 72)
  const row = { id: 101, productId: 7, skuId: 71, purchasable: true, number: 2 }
  await find(vnode, 'popCart').data.on.addDishAction({ obj: row, item: '购物车' })
  await find(vnode, 'popCart').data.on.redDishAction({ obj: row, item: '购物车' })
  await find(vnode, 'product-detail').data.on.addDishAction({ obj: row, item: '购物车' })
  assert.deepEqual(requests, [['add', { productId: 7, skuId: 71, cartId: 101 }], ['sub', { productId: 7, skuId: 71, cartId: 101 }], ['add', { productId: 7, skuId: 71, cartId: 101 }]])
  assert.equal(row.id, 101)
})

test('duplicate cart row controls preserve clicked row identity and selection', async () => {
  const requests = []
  let rows = [
    { id: 101, productId: 7, skuId: 71, number: 1, purchasable: true },
    { id: 102, productId: 7, skuId: 71, number: 2, purchasable: true }
  ]
  const instance = page({
    newAddShoppingCartAdd: async p => { requests.push(['add', json(p)]); return { code: 1 } },
    newShoppingCartSub: async p => { requests.push(['sub', json(p)]); return { code: 1 } },
    getShoppingCartList: async () => ({ code: 1, data: rows.map(row => ({ ...row, number: row.id === 102 ? row.number + delta : row.number })) })
  })
  instance.orderListData = () => rows
  instance.initdishListMut = next => { rows = json(next) }
  instance.computOrderInfo = () => {}
  instance.getDishListDataes = async () => {}
  instance.selectedCartIds = [101]
  instance.cartSelectionInitialized = true
  let delta = 1
  await instance.addDishAction(rows[1], '购物车')
  assert.deepEqual(requests, [['add', { productId: 7, skuId: 71, cartId: 102 }]])
  assert.deepEqual(rows.map(row => [row.id, row.number]), [[101, 1], [102, 3]])
  assert.deepEqual(json(instance.selectedCartIds), [101])
  delta = -1
  await instance.redDishAction(rows[1], '购物车')
  assert.deepEqual(requests[1], ['sub', { productId: 7, skuId: 71, cartId: 102 }])
  assert.deepEqual(rows.map(row => [row.id, row.number]), [[101, 1], [102, 2]])
  assert.deepEqual(json(instance.selectedCartIds), [101])
  await instance.redDishAction(product(), '普通')
  assert.equal(instance.openOrderCartList, true)
  assert.equal(requests.length, 2)
  rows = [rows[1]]
  await instance.redDishAction(product(), '普通')
  assert.deepEqual(requests[2], ['sub', { productId: 7, skuId: 71, cartId: 102 }])
})
