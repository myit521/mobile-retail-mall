const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const { test } = require('node:test')

function page(file, dependencies = {}) {
  let source = fs.readFileSync(path.join(__dirname, '..', file), 'utf8')
  if (file.endsWith('.vue')) source = source.match(/<script>([\s\S]*?)<\/script>/)[1]
  source = source.replace(/^import\s+[\s\S]*?\s+from\s+['"][^'"]+['"][^\n]*/gm, '')
    .replace('export default', 'module.exports =')
  const context = {
    uni: { showToast() {} }, module: { exports: {} }, mapState: () => ({}), mapMutations: () => ({}),
    navBar: {}, Phone: {}, popMask: {}, popCart: {}, ProductDetail: {},
    Status: {}, OrderDetail: {}, StoreInfo: {}, OrderInfo: {}, Empty: {},
    HeadInfo: {}, OrderList: {}, OrderRemark: {}, ...dependencies,
  }
  vm.runInNewContext(source, context)
  const definition = context.module.exports
  const instance = { ...definition, ...(definition.data ? definition.data() : {}), ...definition.methods }
  if (definition.computed && definition.computed.selectedSku) Object.defineProperty(instance, 'selectedSku', { get: definition.computed.selectedSku.bind(instance) })
  return instance
}

test('each specification confirmation uses its new selection even if that product is already in the cart', async () => {
  const requests = []
  const instance = page('pages/index/index.js', {
    newAddShoppingCartAdd: params => { requests.push(JSON.parse(JSON.stringify(params))); return Promise.resolve({ code: 1 }) },
    uni: { showToast() {} },
  })
  instance.getTableOrderDishListes = () => {}
  instance.getDishListDataes = () => {}
  instance.rightIdAndType = { index: 0 }
  instance.orderListDataes = [{ productId: 7, specInfo: '颜色:黑色' }]
  const item = { id: 7, requiresSkuChoice: true, skus: [{ id: 71, label: '白色', enabled: 1, stock: 3, isDefault: 0 }, { id: 72, label: '蓝色', enabled: 1, stock: 7, isDefault: 0 }] }
  for (const id of [71, 72]) {
    instance.openSkuSelection(item)
    instance.selectSku(id)
    await instance.addDishAction(item, '普通')
    await Promise.resolve()
  }
  assert.deepEqual(requests, [{ productId: 7, skuId: 71 }, { productId: 7, skuId: 72 }])
})

test('cart increment preserves the selected cart row specification', async () => {
  let request
  const instance = page('pages/index/index.js', {
    newAddShoppingCartAdd: params => { request = params; return Promise.resolve({ code: 0 }) },
    uni: { showToast() {} },
  })
  instance.flavorDataes = [{ specName: '颜色', specValue: '白色' }]
  await instance.addDishAction({ productId: 7, skuId: 71, purchasable: true, specInfo: '颜色:黑色' }, '购物车')
  assert.equal(request.skuId, 71)
  assert.equal(request.specInfo, undefined)
})

test('product decrement uses its only cart specification', async () => {
  let request
  const instance = page('pages/index/index.js', {
    newShoppingCartSub: params => { request = params; return Promise.resolve({ code: 0 }) },
  })
  instance.orderListDataes = [{ productId: 7, skuId: 72, specInfo: '颜色:白色', number: 1 }]
  await instance.redDishAction({ id: 7 }, '普通')
  assert.equal(request.skuId, 72)
  assert.equal(request.specInfo, undefined)
})

test('product decrement opens the cart when multiple specifications need a choice', async () => {
  const instance = page('pages/index/index.js', {
    newShoppingCartSub: () => { throw new Error('must choose a specific cart row') },
  })
  instance.orderListDataes = [
    { productId: 7, skuId: 72, specInfo: '颜色:白色', number: 1 },
    { productId: 7, specInfo: '颜色:黑色', number: 2 },
  ]
  instance.dishListData = [{ id: 7 }]
  instance.dishListItems = []
  instance.setOrderNum()
  assert.equal(instance.dishListData[0].dishNumber, 3)
  await instance.redDishAction({ id: 7 }, '普通')
  assert.equal(instance.openOrderCartList, true)
})

for (const detected of ['iPhone 15 Pro', 'Apple iPhone 15 Pro', 'iPhone 15 Pro device']) {
  test(`matches the full model before a shorter prefix: ${detected}`, () => {
    const instance = page('pages/phoneModel/index.vue')
    instance.phoneModelList = [{ id: 1, modelName: 'iPhone 15', brand: 'Apple' }, { id: 2, modelName: 'iPhone 15 Pro', brand: 'Apple' }]
    instance.normalizedDetectedModel = instance.normalizeModelName(detected)
    let selected
    instance.loadBrandModels = (brand, id) => { selected = id }
    instance.tryMatchDetectedModel()
    assert.equal(instance.matchedPhoneModel.id, 2)
    assert.equal(selected, 2)
  })
}

test('unknown device does not select recommendations', () => {
  const instance = page('pages/phoneModel/index.vue')
  instance.phoneModelList = [{ id: 1, modelName: 'iPhone 15', brand: 'Apple' }]
  instance.normalizedDetectedModel = 'unknown'
  instance.tryMatchDetectedModel()
  assert.equal(instance.matchedPhoneModel, null)
})

for (const suffix of ['Pro', 'Max', 'Plus', 'Pro Max']) {
  test(`does not substitute the base model when the ${suffix} variant is absent`, () => {
    const instance = page('pages/phoneModel/index.vue')
    instance.phoneModelList = [{ id: 1, modelName: 'iPhone 15', brand: 'Apple' }]
    instance.normalizedDetectedModel = instance.normalizeModelName(`iPhone 15 ${suffix}`)
    instance.loadBrandModels = () => { throw new Error('must not load base model') }
    instance.tryMatchDetectedModel()
    assert.equal(instance.matchedPhoneModel, null)
  })
}

test('reorder restores the cart then navigates to the registered shop tab', async () => {
  const actions = []
  const tabs = JSON.parse(fs.readFileSync(path.join(__dirname, '../pages.json'), 'utf8').replace(/\/\/[^\n]*/g, '')).tabBar.list
  const instance = page('pages/details/index.js', {
    delShoppingCart: async () => { actions.push('clear') },
    repetitionOrder: async id => { actions.push(`restore:${id}`); return { code: 1 } },
    uni: {
      switchTab: ({ url }) => { assert.ok(tabs.some(tab => '/' + tab.pagePath === url)); actions.push('shop') },
      redirectTo: () => { actions.push('invalid redirect') },
    },
  })
  await instance.oneMoreOrder(42)
  await Promise.resolve()
  assert.deepEqual(actions, ['clear', 'restore:42', 'shop'])
})

for (const [file, method] of [['pages/my/my.vue', 'oneOrderFun'], ['pages/historyOrder/historyOrder.vue', 'oneMoreOrder']]) {
  test(`${file} reorder switches to the shop tab after restoring the cart`, async () => {
    const actions = []
    const instance = page(file, {
      getOrderPage() {}, getCurrentPages: () => [{ route: 'pages/my/my' }],
      delShoppingCart: async () => { actions.push('clear') },
      repetitionOrder: async id => { actions.push(`restore:${id}`); return { code: 1 } },
      uni: {
        switchTab: ({ url }) => { actions.push(url) },
        navigateBack: () => { actions.push('back') },
      },
    })
    await instance[method](42)
    await Promise.resolve()
    assert.deepEqual(actions, ['clear', 'restore:42', '/pages/index/index'])
  })
}

function historyPage() {
  const pending = []
  const instance = page('pages/historyOrder/historyOrder.vue', {
    getOrderPage: params => new Promise(resolve => { pending.push({ params, resolve }) }),
    setTimeout: callback => callback(),
    uni: { showLoading() {}, hideLoading() {}, stopPullDownRefresh() {} },
  })
  async function complete(index, id, total = 30) {
    pending[index].resolve({ code: 1, data: { records: [{ id, orderDetailList: [] }], total } })
    for (let i = 0; i < 5; i++) await Promise.resolve()
  }
  return { instance, pending, complete }
}

test('history ignores an old filter response including after switching back to the same filter', async () => {
  const { instance, complete } = historyPage()
  instance.getList()
  instance.changeTab(1)
  instance.changeTab(0)
  await complete(2, 'current', 7)
  await complete(1, 'other', 99)
  await complete(0, 'old', 88)
  assert.deepEqual(Array.from(instance.recentOrdersList, row => row.id), ['current'])
  assert.equal(instance.pageInfo.total, 7)
})

test('history refresh ignores an older response for the same filter', async () => {
  const { instance, complete } = historyPage()
  instance.getList()
  instance.onPullDownRefresh()
  await complete(1, 'fresh', 5)
  await complete(0, 'old', 99)
  assert.deepEqual(Array.from(instance.recentOrdersList, row => row.id), ['fresh'])
  assert.equal(instance.pageInfo.total, 5)
})

test('history serializes pagination without skipping or dropping legitimate pages', async () => {
  const { instance, pending, complete } = historyPage()
  instance.getList()
  await complete(0, 'first')
  instance.lower()
  instance.onReachBottom()
  instance.lower()
  assert.equal(pending.length, 2)
  assert.equal(instance.pageInfo.page, 2)
  await complete(1, 'second')
  instance.onReachBottom()
  assert.equal(pending[2].params.page, 3)
  await complete(2, 'third')
  assert.deepEqual(Array.from(instance.recentOrdersList, row => row.id), ['first', 'second', 'third'])
})

test('history refresh rejects a pending previous page and waits for the new first page', async () => {
  const { instance, pending, complete } = historyPage()
  instance.getList()
  await complete(0, 'first')
  instance.lower()
  instance.onPullDownRefresh()
  instance.lower()
  assert.equal(pending.length, 3)
  await complete(1, 'old second', 99)
  assert.equal(instance.recentOrdersList.length, 0)
  assert.equal(instance.pageInfo.total, 0)
  instance.onReachBottom()
  instance.lower()
  assert.equal(pending.length, 3)
  await complete(2, 'fresh', 14)
  instance.lower()
  assert.equal(pending[3].params.page, 2)
  await complete(3, 'fresh second', 14)
  assert.deepEqual(Array.from(instance.recentOrdersList, row => row.id), ['fresh', 'fresh second'])
})

function computed(instance, names) {
  for (const name of names) Object.defineProperty(instance, name, { get: instance.computed[name].bind(instance), configurable: true })
  return instance
}
const json = value => JSON.parse(JSON.stringify(value))
const validRows = () => [
  { id: 101, productId: 7, number: 2, amount: 0.1, purchasable: true },
  { id: 102, productId: 8, number: 3, amount: 99, purchasable: false, invalidReason: '已下架' },
  { id: 103, productId: 7, number: 1, amount: 0.2, purchasable: true },
]
function shop(dependencies = {}) {
  const instance = computed(page('pages/index/index.js', { uni: { showToast() {}, navigateTo() {} }, ...dependencies }), ['orderListDataes'])
  let rows = []
  instance.orderListData = () => rows
  instance.initdishListMut = value => { rows = value }
  instance.shopStatus = 1
  return instance
}
function confirmation(dependencies = {}) {
  const instance = computed(page('pages/order/index.js', { uni: { showToast() {}, redirectTo() {} }, ...dependencies }), ['orderListDataes', 'orderDataes'])
  instance.checkoutCartIds = () => [101]
  instance.setCheckoutCartIds = () => {}
  return instance
}
const previewResponse = amount => ({ code: 1, data: { items: [{ id: 101, number: 2, amount: amount / 2, image: '/pages/old.png' }], totalCount: 2, amount } })

test('cart refresh preserves deselection including empty and selects only new valid rows', async () => {
  let rows = validRows()
  const instance = shop({ getShoppingCartList: async () => ({ code: 1, data: rows }) })
  await instance.getTableOrderDishListes()
  assert.deepEqual(json(instance.selectedCartIds), [101, 103])
  instance.toggleCartItem(rows[1])
  assert.deepEqual(json(instance.selectedCartIds), [101, 103])
  assert.equal(instance.orderDishNumber, 3)
  assert.equal(instance.orderDishPrice, 0.4)
  instance.toggleCartItem(rows[0])
  await instance.getTableOrderDishListes()
  assert.deepEqual(json(instance.selectedCartIds), [103])
  assert.equal(instance.orderDishPrice, 0.2)
  instance.toggleCartItem(rows[2])
  await instance.getTableOrderDishListes()
  assert.deepEqual(json(instance.selectedCartIds), [])
  rows = [...rows, { id: 104, number: 1, amount: 2, purchasable: true }]
  await instance.getTableOrderDishListes()
  assert.deepEqual(json(instance.selectedCartIds), [104])
})

for (const change of ['deleted', 'invalid']) {
  test(`cart refresh removes selected ${change} IDs`, async () => {
    let rows = validRows()
    const instance = shop({ getShoppingCartList: async () => ({ code: 1, data: rows }) })
    await instance.getTableOrderDishListes()
    rows = change === 'deleted' ? rows.slice(0, 2) : rows.map(row => row.id === 103 ? { ...row, purchasable: false } : row)
    await instance.getTableOrderDishListes()
    assert.deepEqual(json(instance.selectedCartIds), [101])
  })
}

test('checkout saves a copied selection before navigation and guards empty or closed shop', () => {
  const actions = []
  const instance = shop({ uni: { showToast() {}, navigateTo: ({ url }) => actions.push(url) } })
  const rows = validRows()
  instance.syncCartSelection(rows)
  instance.initdishListMut(rows)
  instance.computOrderInfo()
  instance.setCheckoutCartIds = ids => { actions.push(json(ids)); assert.notEqual(ids, instance.selectedCartIds) }
  instance.goCheckout()
  assert.deepEqual(actions, [[101, 103], '/pages/order/index'])
  instance.shopStatus = 0
  instance.goCheckout()
  instance.shopStatus = 1
  instance.selectedCartIds = []
  instance.goCheckout()
  assert.equal(actions.length, 2)
})

test('failed removal leaves cart unchanged; successful removal refreshes invalid rows too', async () => {
  const messages = []
  let mode = 'network'
  let refreshes = 0
  const instance = shop({
    getShoppingCartList: async () => { refreshes++; return { code: 1, data: validRows().filter(row => row.id !== 102) } },
    removeShoppingCartItem: async id => { assert.equal(id, 102); if (mode === 'network') throw new Error('断网'); return { code: mode === 'success' ? 1 : 0, msg: '移除失败' } },
    uni: { showToast: ({ title }) => messages.push(title) },
  })
  instance.initdishListMut(validRows())
  await instance.removeCartItem(instance.orderListDataes[1])
  assert.equal(instance.orderListDataes.length, 3)
  mode = 'business'
  await instance.removeCartItem(instance.orderListDataes[1])
  assert.equal(instance.orderListDataes.length, 3)
  assert.ok(messages.includes('移除失败'))
  mode = 'success'
  await instance.removeCartItem(instance.orderListDataes[1])
  assert.equal(refreshes, 1)
  assert.deepEqual(instance.orderListDataes.map(row => row.id), [101, 103])
})

test('confirmation uses server amount and sends only one submit', async () => {
  let finish
  const calls = []
  const navigations = []
  const selections = []
  const instance = confirmation({
    previewOrder: async params => { assert.deepEqual(json(params), { cartIds: [101] }); return previewResponse(25) },
    submitOrderSubmit: params => { calls.push(json(params)); return new Promise(resolve => { finish = resolve }) },
    uni: { showToast() {}, redirectTo: ({ url }) => navigations.push(url) },
  })
  instance.setCheckoutCartIds = ids => selections.push(json(ids))
  await instance.loadPreview()
  assert.equal(instance.orderDishNumber, 2)
  assert.equal(instance.orderListDataes.length, 1)
  assert.equal(instance.orderDataes[0].image, '/static/imgDefault.png')
  const first = instance.submitOrder()
  const second = instance.submitOrder()
  assert.equal(calls.length, 1)
  assert.deepEqual(calls[0], { cartIds: [101], amount: 25, payMethod: 1, remark: '' })
  finish({ code: 1, data: { id: 99 } })
  await Promise.all([first, second])
  await instance.submitOrder()
  assert.equal(calls.length, 1)
  assert.equal(instance.submitted, true)
  assert.equal(instance.submitting, false)
  assert.deepEqual(selections, [[]])
  assert.deepEqual(navigations, ['/pages/details/index?orderId=99'])
})

for (const newerFailure of [false, true]) {
  test(`preview ignores stale success after newer ${newerFailure ? 'failure' : 'success'}`, async () => {
    const pending = []
    let submissions = 0
    const instance = confirmation({ previewOrder: () => new Promise(resolve => pending.push(resolve)), submitOrderSubmit: () => { submissions++; return new Promise(() => {}) } })
    const first = instance.loadPreview()
    const second = instance.loadPreview()
    await instance.submitOrder()
    assert.equal(submissions, 0)
    pending[1](newerFailure ? { code: 0, msg: '库存不足' } : previewResponse(25))
    await second
    pending[0](previewResponse(1))
    await first
    if (newerFailure) {
      assert.equal(instance.preview, null)
      assert.equal(instance.previewError, '库存不足')
      await instance.submitOrder()
      assert.equal(submissions, 0)
    } else assert.equal(instance.preview.amount, 25)
    assert.equal(instance.previewLoading, false)
  })
}

test('preview completed after unload cannot become ready or submit', async () => {
  let finish
  let calls = 0
  const instance = confirmation({ previewOrder: () => new Promise(resolve => { finish = resolve }), submitOrderSubmit: () => { calls++ } })
  const pending = instance.loadPreview()
  instance.onUnload()
  finish(previewResponse(25))
  await pending
  assert.equal(instance.preview, null)
  await instance.submitOrder()
  assert.equal(calls, 0)
})

test('empty selection and network preview failure cannot submit', async () => {
  let calls = 0
  const instance = confirmation({ previewOrder: async () => { throw new Error('断网') }, submitOrderSubmit: () => calls++ })
  instance.checkoutCartIds = () => []
  await instance.loadPreview()
  assert.equal(instance.previewError, '请先选择商品')
  await instance.submitOrder()
  instance.checkoutCartIds = () => [101]
  await instance.loadPreview()
  assert.equal(instance.previewError, '断网')
  await instance.submitOrder()
  assert.equal(calls, 0)
})

for (const networkFailure of [false, true]) {
  test(`submit ${networkFailure ? 'network' : 'business'} failure invalidates preview and permits retry after reload`, async () => {
    let calls = 0
    const instance = confirmation({
      previewOrder: async () => previewResponse(25),
      submitOrderSubmit: async params => {
        calls++
        assert.equal(params.remark, '保留备注')
        if (calls === 1) { if (networkFailure) throw new Error('断网'); return { code: 0, msg: '库存不足' } }
        return { code: 1, data: { id: 99 } }
      },
    })
    instance.setCheckoutCartIds = ids => assert.deepEqual(json(ids), [])
    instance.remark = '保留备注'
    await instance.loadPreview()
    await instance.submitOrder()
    assert.equal(instance.submitting, false)
    assert.equal(instance.preview, null)
    assert.deepEqual(instance.checkoutCartIds(), [101])
    await instance.submitOrder()
    assert.equal(calls, 1)
    await instance.loadPreview()
    await instance.submitOrder()
    assert.equal(calls, 2)
    assert.equal(instance.submitted, true)
  })
}

test('navigation failure after creation retains submitted gate and permits detail navigation retry', async () => {
  let calls = 0
  let navigations = 0
  const instance = confirmation({
    previewOrder: async () => previewResponse(25),
    submitOrderSubmit: async () => { calls++; return { code: 1, data: { id: 99 } } },
    uni: { showToast() {}, redirectTo: options => { navigations++; if (navigations === 1) options.fail() } },
  })
  await instance.loadPreview()
  await instance.submitOrder()
  assert.equal(instance.submitted, true)
  assert.equal(instance.createdOrderId, 99)
  await instance.submitOrder()
  instance.goCreatedOrder()
  assert.equal(calls, 1)
  assert.equal(navigations, 2)
})

test('remark is saved before redirect and back leaves checkout IDs intact', async () => {
  const actions = []
  const state = { checkoutCartIds: [101], remarkData: '旧备注' }
  const dependencies = {
    mapState: names => Object.fromEntries(names.map(name => [name, () => state[name]])),
    mapMutations: () => ({ setRemark: value => { state.remarkData = value }, setCheckoutCartIds: ids => { state.checkoutCartIds = ids } }),
    uni: { redirectTo: ({ url }) => actions.push([url, state.remarkData]) },
  }
  const entry = page('pages/order/index.js', dependencies)
  entry.remark = '旧备注'
  entry.goRemark()
  assert.deepEqual(actions.pop(), ['/pages/remark/index', '旧备注'])
  assert.deepEqual(state.checkoutCartIds, [101])
  const instance = page('pages/remark/index.vue', dependencies)
  instance.onLoad()
  assert.equal(instance.remark, '旧备注')
  instance.remark = '新备注'
  instance.handleSaveRemark()
  assert.deepEqual(actions, [['/pages/order/index', '新备注']])
  instance.remark = '未保存'
  instance.goBack()
  assert.equal(state.remarkData, '新备注')
  assert.deepEqual(state.checkoutCartIds, [101])
  const order = confirmation({ previewOrder: async () => previewResponse(25) })
  order.remarkData = () => state.remarkData
  order.onLoad()
  assert.equal(order.remark, '新备注')
  await Promise.resolve()
})

test('checkout mutation copies IDs and API methods preserve exact request contracts', async () => {
  let storeSource = fs.readFileSync(path.join(__dirname, '../store/index.js'), 'utf8').replace(/^import.*$/gm, '').replace('export default store', 'module.exports = store')
  const storeContext = { module: { exports: {} }, Vue: { use() {} }, Vuex: { Store: function (options) { return options } } }
  vm.runInNewContext(storeSource, storeContext)
  const store = storeContext.module.exports
  assert.deepEqual(json(store.state.checkoutCartIds), [])
  const ids = [101]
  store.mutations.setCheckoutCartIds(store.state, ids)
  ids.push(103)
  assert.deepEqual(json(store.state.checkoutCartIds), [101])
  let source = fs.readFileSync(path.join(__dirname, '../pages/api/api.js'), 'utf8').replace(/^import.*$/gm, '').replace(/export const /g, 'var ')
  const requests = []
  const api = { request: options => { requests.push(json(options)); return Promise.resolve() } }
  vm.runInNewContext(source, api)
  await api.previewOrder({ cartIds: [101] })
  await api.removeShoppingCartItem(102)
  await api.submitOrderSubmit({ cartIds: [101], amount: 25, payMethod: 1, remark: '备注' })
  assert.deepEqual(requests, [
    { url: '/user/order/preview', method: 'POST', params: { cartIds: [101] } },
    { url: '/user/shoppingCart/items/102', method: 'DELETE' },
    { url: '/user/order/submit', method: 'POST', params: { cartIds: [101], amount: 25, payMethod: 1, remark: '备注' } },
  ])
})

test('cart emits row selection and removal while templates bind tested checkout methods', () => {
  const emitted = []
  const instance = page('pages/index/components/popCart.vue')
  instance.$emit = (...args) => emitted.push(args)
  const row = validRows()[0]
  instance.toggleCartItem(row)
  instance.removeCartItem(row)
  assert.deepEqual(emitted, [['toggleCartItem', row], ['removeCartItem', row]])
  const cart = fs.readFileSync(path.join(__dirname, '../pages/index/components/popCart.vue'), 'utf8')
  assert.match(cart, /:key="obj.id"/)
  assert.match(cart, /:disabled="obj.purchasable !== true"/)
  assert.match(cart, /obj.invalidReason/)
  assert.match(cart, /@click.stop="toggleCartItem\(obj\)"/)
  assert.match(cart, /@click.stop="removeCartItem\(obj\)"/)
  const shopTemplate = fs.readFileSync(path.join(__dirname, '../pages/index/index.vue'), 'utf8')
  assert.match(shopTemplate, /:selectedCartIds="selectedCartIds"/)
  assert.match(shopTemplate, /@toggleCartItem="toggleCartItem"/)
  assert.match(shopTemplate, /@removeCartItem="removeCartItem"/)
  assert.match(shopTemplate, /@click="goCheckout"/)
  const order = fs.readFileSync(path.join(__dirname, '../pages/order/index.vue'), 'utf8')
  assert.match(order, /@click="submitOrder"/)
  assert.match(order, /:disabled="previewLoading \|\| !preview \|\| submitting \|\| submitted"/)
  assert.match(order, /@click="loadPreview"/)
  assert.match(order, /@click="goCreatedOrder"/)
})

for (const rejection of [{ msg: '库存已变化' }, { data: { msg: '网络请求失败' } }]) {
  test(`request-wrapper rejection shows its message: ${JSON.stringify(rejection)}`, async () => {
    const expected = rejection.msg || rejection.data.msg
    const messages = []
    const instance = shop({ removeShoppingCartItem: async () => { throw rejection }, uni: { showToast: ({ title }) => messages.push(title) } })
    instance.initdishListMut(validRows())
    await instance.removeCartItem(validRows()[0])
    assert.deepEqual(messages, [expected])
    assert.equal(instance.orderListDataes.length, 3)
    const order = confirmation({ previewOrder: async () => { throw rejection }, submitOrderSubmit: async () => { throw rejection } })
    await order.loadPreview()
    assert.equal(order.previewError, expected)
    order.preview = previewResponse(25).data
    order.previewCartIds = [101]
    await order.submitOrder()
    assert.equal(order.previewError, expected)
    assert.equal(order.preview, null)
  })
}

for (const outcome of ['success', 'business failure', 'network failure']) {
  test(`late submit ${outcome} cannot hijack a new checkout after unload`, async () => {
    let finish, reject
    let requests = 0
    let previews = 0
    let ids = [101]
    const navigations = []
    const toasts = []
    const instance = confirmation({
      previewOrder: async () => { previews++; return previewResponse(25) },
      submitOrderSubmit: () => { requests++; return new Promise((resolve, fail) => { finish = resolve; reject = fail }) },
      uni: { redirectTo: ({ url }) => navigations.push(url), showToast: options => toasts.push(options), navigateBack() {} },
    })
    instance.checkoutCartIds = () => ids
    instance.setCheckoutCartIds = value => { ids = value }
    await instance.loadPreview()
    const pending = instance.submitOrder()
    instance.goBack()
    instance.onUnload()
    ids = [202]
    if (outcome === 'network failure') reject({ data: { msg: '旧请求断网' } })
    else finish(outcome === 'success' ? { code: 1, data: { id: 99 } } : { code: 0, msg: '旧请求库存不足' })
    await pending
    assert.deepEqual(json(ids), [202])
    assert.deepEqual(navigations, [])
    assert.deepEqual(toasts, [])
    assert.equal(instance.previewError, '')
    assert.equal(instance.submitting, true, 'stale finally must not release the old submission gate')
    if (outcome === 'success') {
      assert.equal(instance.submitted, true)
      assert.equal(instance.createdOrderId, 99)
    }
    await instance.loadPreview()
    await instance.submitOrder()
    instance.goCreatedOrder()
    assert.equal(previews, 1)
    assert.equal(requests, 1)
    assert.deepEqual(navigations, [])
  })
}

test('detail navigation failure callback after unload stays quiet', async () => {
  let navigationFailed
  const toasts = []
  const instance = confirmation({
    previewOrder: async () => previewResponse(25),
    submitOrderSubmit: async () => ({ code: 1, data: { id: 99 } }),
    uni: { redirectTo: options => { navigationFailed = options.fail }, showToast: options => toasts.push(options) },
  })
  await instance.loadPreview()
  await instance.submitOrder()
  instance.onUnload()
  navigationFailed()
  assert.deepEqual(toasts, [])
})

// Full-review request ownership and lifecycle regressions use the current page methods.
function deferred() {
  let resolve, reject
  const promise = new Promise((r, j) => {
    resolve = r
    reject = j
  })
  return { promise, resolve, reject }
}
function searchPage() {
  const pending = [],
    effects = []
  const instance = page('pages/search/index.vue', {
    searchProducts: () => {
      const d = deferred()
      pending.push(d)
      return d.promise
    },
    setTimeout,
    clearTimeout,
    uni: {
      showToast: x => effects.push(['toast', x]),
      setStorageSync: (_, x) => effects.push(['history', json(x)])
    }
  })
  return { instance, pending, effects }
}
for (const oldFailure of [false, true])
  test('search preserves newer results against stale ' + (oldFailure ? 'failure' : 'success'), async () => {
    const { instance, pending, effects } = searchPage()
    const a = instance.runSearch('same'),
      b = instance.runSearch('same')
    pending[1].resolve({ data: [{ id: 'B' }] })
    await b
    oldFailure ? pending[0].reject(Error('old')) : pending[0].resolve({ data: [{ id: 'A' }] })
    await a
    assert.equal(instance.resultList[0].id, 'B')
    assert.deepEqual(
      effects.map(x => x[0]),
      ['history']
    )
  })
test('search stale finally cannot stop current loading', async () => {
  const { instance, pending } = searchPage()
  const a = instance.runSearch('A'),
    b = instance.runSearch('B')
  pending[0].reject(Error('old'))
  await a
  assert.equal(instance.loading, true)
  pending[1].resolve({ data: [{ id: 'B' }] })
  await b
})
for (const value of ['', 'changed'])
  test('search input invalidates before debounce: ' + value, async () => {
    const { instance, pending, effects } = searchPage()
    const a = instance.runSearch('A')
    instance.handleInput({ detail: { value } })
    pending[0].resolve({ data: [{ id: 'A' }] })
    await a
    instance.clearDebounce()
    assert.deepEqual(json(instance.resultList), [])
    assert.deepEqual(effects, [])
    assert.equal(instance.loading, false)
  })
for (const fail of [false, true])
  test('search unload ignores late ' + (fail ? 'failure' : 'success'), async () => {
    const { instance, pending, effects } = searchPage()
    const a = instance.runSearch('A')
    instance.onUnload()
    fail ? pending[0].reject(Error('old')) : pending[0].resolve({ data: [{ id: 'A' }] })
    await a
    assert.deepEqual(json(instance.resultList), [])
    assert.deepEqual(effects, [])
  })
function modelsPage() {
  const products = [],
    brands = [],
    effects = []
  const instance = page('pages/phoneModel/index.vue', {
    getProductListByPhoneModel: () => {
      const d = deferred()
      products.push(d)
      return d.promise
    },
    getPhoneModelListByBrand: () => {
      const d = deferred()
      brands.push(d)
      return d.promise
    },
    uni: { showToast: x => effects.push(x) }
  })
  return { instance, products, brands, effects }
}
for (const fail of [false, true])
  test('model selection keeps newest products against stale ' + (fail ? 'failure' : 'success'), async () => {
    const { instance, products, effects } = modelsPage()
    const a = instance.selectPhoneModel({ id: 1, modelName: 'A' }),
      b = instance.selectPhoneModel({ id: 2, modelName: 'B' })
    products[1].resolve({ code: 1, data: [{ id: 'B' }] })
    await b
    fail ? products[0].reject(Error('old')) : products[0].resolve({ code: 1, data: [{ id: 'A' }] })
    await a
    assert.equal(instance.productList[0].id, 'B')
    assert.deepEqual(effects, [])
  })
test('stale product finally preserves new loading', async () => {
  const { instance, products } = modelsPage()
  const a = instance.loadProducts(1),
    b = instance.loadProducts(2)
  products[0].reject(Error('old'))
  await a
  assert.equal(instance.loadingProducts, true)
  products[1].resolve({ code: 1, data: [] })
  await b
})
for (const reset of ['brand', 'clear', 'unload'])
  test('product selection invalidation: ' + reset, async () => {
    const { instance, products, brands, effects } = modelsPage()
    const a = instance.selectPhoneModel({ id: 1, modelName: 'A' })
    let b
    if (reset === 'unload') instance.onUnload()
    else b = instance.selectBrand(reset === 'clear' ? '' : 'new')
    products[0].resolve({ code: 1, data: [{ id: 'old' }] })
    await a
    assert.deepEqual(json(instance.productList), [])
    assert.deepEqual(effects, [])
    if (brands[0]) {
      brands[0].resolve({ code: 1, data: [] })
      await b
    }
  })
test('brand response and finally are owned by newest selection', async () => {
  const { instance, brands, effects } = modelsPage()
  const a = instance.selectBrand('A'),
    b = instance.selectBrand('B')
  brands[0].reject(Error('old'))
  await a
  assert.equal(instance.loadingModels, true)
  brands[1].resolve({ code: 1, data: [{ id: 2, modelName: 'B' }] })
  await b
  assert.equal(instance.modelOptions[0].id, 2)
  assert.deepEqual(effects, [])
})
function detailPage() {
  const timers = new Map(),
    details = [],
    cancels = []
  let serial = 0,
    now = new Date('2026-10-19T12:00:00').getTime()
  const Clock = class extends Date {
    constructor(value) {
      super(value === undefined ? now : value)
    }
  }
  const instance = page('pages/details/index.js', {
    Date: Clock,
    setTimeout: fn => {
      timers.set(++serial, fn)
      return serial
    },
    clearTimeout: id => timers.delete(id),
    getOrderDetail: () => {
      const d = deferred()
      details.push(d)
      return d.promise
    },
    cancelOrder: () => {
      const d = deferred()
      cancels.push(d)
      return d.promise
    }
  })
  instance.initdishListMut = () => {}
  instance.orderDetailsData = { id: 7, status: 1 }
  instance.$refs = {
    commonPopup: {
      open() {
        throw Error('destroyed ref accessed')
      }
    }
  }
  return {
    instance,
    timers,
    details,
    cancels,
    advance: () => {
      now += 16 * 60 * 1000
    }
  }
}
test('countdown stops on unload and cannot cancel after expiry', () => {
  const { instance, timers, cancels, advance } = detailPage()
  instance.runTimeBack('2026-10-19 12:00:00')
  if (instance.onUnload) instance.onUnload()
  advance()
  for (const fn of [...timers.values()]) fn()
  assert.equal(timers.size, 0)
  assert.equal(cancels.length, 0)
})
test('unloaded detail ignores cancellation already in flight', async () => {
  const { instance, cancels } = detailPage()
  const pending = instance.cancel('center', { id: 7 })
  instance.onUnload()
  cancels[0].resolve({ code: 1 })
  await pending
  await Promise.resolve()
  assert.equal(instance.showConfirm, false)
  assert.equal(instance.textTip, '')
  assert.equal(instance.orderId, null)
})
test('late detail load cannot restart countdown after unload', async () => {
  const { instance, details, timers } = detailPage()
  const pending = instance.getBaseData(7)
  instance.onUnload()
  details[0].resolve({
    code: 1,
    data: { id: 7, status: 1, orderTime: new Date().toISOString(), orderDetailList: [] }
  })
  await pending
  await Promise.resolve()
  assert.equal(timers.size, 0)
  assert.deepEqual(json(instance.orderDetailsData), { id: 7, status: 1 })
})
test('repeated live detail refresh owns only one timer and stops when paid', async () => {
  const { instance, details, timers } = detailPage()
  for (const status of [1, 1, 2]) {
    const pending = instance.getBaseData(7)
    details
      .at(-1)
      .resolve({ code: 1, data: { id: 7, status, orderTime: '2026-10-19 12:00:00', orderDetailList: [] } })
    await pending
    await Promise.resolve()
    assert.equal(timers.size, status === 1 ? 1 : 0)
  }
})

for (const target of ['products', 'brands']) {
  for (const fail of [false, true])
    test('model unload suppresses ' + target + ' late ' + (fail ? 'failure' : 'success'), async () => {
      const { instance, products, brands, effects } = modelsPage()
      const pending = target === 'products' ? instance.loadProducts(1) : instance.loadBrandModels('A', 1)
      instance.onUnload()
      const loading = target === 'products' ? instance.loadingProducts : instance.loadingModels
      const request = (target === 'products' ? products : brands)[0]
      if (fail) request.reject(Error('old'))
      else request.resolve({ code: 1, data: [{ id: 1, modelName: 'A' }] })
      await pending
      assert.deepEqual(json(instance.productList), [])
      assert.deepEqual(json(instance.modelOptions), [])
      assert.equal(target === 'products' ? instance.loadingProducts : instance.loadingModels, loading)
      assert.deepEqual(effects, [])
    })
}
test('newest search and products failures remain visible', async () => {
  const search = searchPage(),
    models = modelsPage()
  const a = search.instance.runSearch('current'),
    b = models.instance.selectPhoneModel({ id: 1, modelName: 'current' })
  search.pending[0].reject(Error('current'))
  models.products[0].reject(Error('current'))
  await Promise.all([a, b])
  assert.equal(search.effects[0][0], 'toast')
  assert.equal(search.instance.loading, false)
  assert.equal(models.effects[0].title, '推荐商品加载失败')
  assert.equal(models.instance.loadingProducts, false)
})
test('unloaded phone list load cannot mutate state or trigger detection', async () => {
  const request = deferred(),
    effects = []
  const instance = page('pages/phoneModel/index.vue', {
    getPhoneModelList: () => request.promise,
    uni: { showToast: x => effects.push(x) }
  })
  instance.detectPhoneModel = () => effects.push('detect')
  const pending = instance.initPage()
  instance.onUnload()
  request.resolve({ code: 1, data: [{ id: 1, brand: 'A' }] })
  await pending
  assert.deepEqual(json(instance.phoneModelList), [])
  assert.deepEqual(json(instance.brandOptions), [])
  assert.deepEqual(effects, [])
})
