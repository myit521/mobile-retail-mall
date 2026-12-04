import { mount } from '@vue/test-utils'
import Dashboard from '@/views/dashboard/components/orderList.vue'
import Orders from '@/views/orderDetails/index.vue'
import Category from '@/views/category/index.vue'
import Employee from '@/views/employee/index.vue'
import { getOrderDetailPage, queryOrderDetailById } from '@/api/order'
import { getCategoryPage } from '@/api/category'
import { getEmployeeList } from '@/api/employee'
import { getProductPage } from '@/api/product'
jest.mock('@/api/order', () => ({
  getOrderDetailPage: jest.fn(() => Promise.resolve({ data: { code: 1, data: { records: [], total: 0 } } })),
  queryOrderDetailById: jest.fn(() => Promise.resolve({ data: { code: 1, data: { orderDetailList: [] } } })),
  getOrderListBy: jest.fn(() => Promise.resolve({ data: { code: 1, data: {} } }))
}))
jest.mock('@/api/category', () => ({
  getCategoryPage: jest.fn(() => Promise.resolve({ data: { code: 1, data: { records: [], total: 0 } } }))
}))
jest.mock('@/api/employee', () => ({
  getEmployeeList: jest.fn(() => Promise.resolve({ data: { code: 1, data: { records: [], total: 0 } } }))
}))
jest.mock('@/api/product', () => ({
  getProductPage: jest.fn(() => Promise.resolve({ data: { code: 1, data: { records: [], total: 0 } } })),
  getCategoryListForProduct: jest.fn(() => Promise.resolve({ data: { code: 1, data: [] } }))
}))
jest.mock('@/api/phoneModel', () => ({
  getPhoneModelList: jest.fn(() => Promise.resolve({ data: { code: 1, data: [] } }))
}))
jest.mock('@/store/modules/user', () => ({ UserModule: { roles: ['ADMIN'], name: 'admin' } }))
const Input = {
  props: ['value'],
  template:
    '<div><input :value="value" @input="$emit(\'input\', $event.target.value)"><button class="clear" @click="$emit(\'input\', \'\'); $emit(\'clear\')">clear</button></div>'
}
const Button = { template: '<button @click="$emit(\'click\', $event)"><slot/></button>' }
const Table = { props: ['data'], template: '<div class="rows">{{ JSON.stringify(data) }}</div>' }
const wrap = (c: any) =>
  mount(c, {
    mocks: {
      $route: { query: {} },
      $router: { push: jest.fn() },
      $message: { error: jest.fn(), success: jest.fn() }
    },
    stubs: {
      'el-input': Input,
      'el-button': Button,
      'el-table': Table,
      'el-dialog': { template: '<div><slot/><slot name="footer"/></div>' },
      'el-badge': true,
      'el-select': true,
      'el-option': true,
      'el-table-column': true,
      'el-pagination': true,
      'el-form': true,
      'el-form-item': true,
      'el-scrollbar': { template: '<div><slot/></div>' },
      'el-checkbox': true,
      'el-date-picker': true,
      'head-lable': true,
      'input-auto-complete': true,
      'tab-change': true,
      Empty: true
    }
  })
const flush = async () => {
  for (let i = 0; i < 5; i++) await Promise.resolve()
}
beforeEach(() => jest.clearAllMocks())
it('renders usable product name input with Enter, query and clear handlers', async () => {
  const compiler = require('vue-template-compiler')
  const source = require('fs').readFileSync(
    require('path').join(__dirname, '../../../src/views/product/index.vue'),
    'utf8'
  )
  expect(compiler.compile(compiler.parseComponent(source).template.content).errors).toEqual([])
  const Product = require('@/views/product/index.vue').default
  const w = wrap(Product)
  await flush()
  ;(getProductPage as jest.Mock).mockClear()
  const input = w.find('input')
  await input.setValue('phone')
  await input.trigger('keyup.enter')
  await flush()
  expect((input.element as HTMLInputElement).value).toBe('phone')
  expect(getProductPage).toHaveBeenLastCalledWith(expect.objectContaining({ name: 'phone' }))
  await w.find('button.normal-btn').trigger('click')
  await flush()
  expect(getProductPage).toHaveBeenLastCalledWith(expect.objectContaining({ name: 'phone' }))
  await w.find('button.clear').trigger('click')
  await flush()
  expect((input.element as HTMLInputElement).value).toBe('')
  expect(getProductPage).toHaveBeenLastCalledWith(expect.objectContaining({ name: undefined }))
  w.destroy()
})
it.each([0, 1, 2])('dashboard opens first remaining order for %s records', async count => {
  const w = wrap(Dashboard)
  await flush()
  const vm: any = w.vm
  const records = Array.from({ length: count }, (_, i) => ({ id: i + 10, status: 2 }))
  let finish: any
  ;(getOrderDetailPage as jest.Mock).mockReturnValueOnce(new Promise(resolve => (finish = resolve)))
  Object.assign(vm, { dialogOrderStatus: 2, status: 2, isAutoNext: true, isTableOperateBtn: false })
  ;(queryOrderDetailById as jest.Mock).mockClear()
  const pending = vm.getOrderListData(2)
  finish({ data: { code: 1, data: { records, total: count } } })
  await pending
  await flush()
  expect(vm.orderData).toEqual(records)
  expect(vm.counts).toBe(count)
  expect(queryOrderDetailById).toHaveBeenCalledTimes(count ? 1 : 0)
  if (count) expect(queryOrderDetailById).toHaveBeenCalledWith({ orderId: 10 })
  w.destroy()
})
it.each([
  { isAutoNext: false, isTableOperateBtn: false },
  { isAutoNext: true, isTableOperateBtn: true }
])('dashboard respects disabled auto-next and table actions %o', async flags => {
  const w = wrap(Dashboard)
  await flush()
  const vm: any = w.vm
  Object.assign(vm, { dialogOrderStatus: 2, status: 2, ...flags })
  ;(queryOrderDetailById as jest.Mock).mockClear()
  ;(getOrderDetailPage as jest.Mock).mockResolvedValueOnce({
    data: { code: 1, data: { records: [{ id: 10, status: 2 }], total: 1 } }
  })
  await vm.getOrderListData(2)
  expect(queryOrderDetailById).not.toHaveBeenCalled()
  w.destroy()
})
it.each([
  ['orders', Orders],
  ['dashboard', Dashboard]
])('%s safely renders historical and unknown status', async (_, Component: any) => {
  const w = wrap(Component)
  await flush()
  const vm: any = w.vm
  for (const [status, label] of [
    [4, '待取货'],
    [999, '未知状态'],
    [2, '待确认'],
    [5, '已完成']
  ]) {
    vm.dialogOrderStatus = status
    vm.dialogVisible = true
    await vm.$nextTick()
    expect(w.find('.order-status').text()).toBe(label)
  }
  w.destroy()
})
it.each([
  ['category', Category, getCategoryPage, 'name'],
  ['employee', Employee, getEmployeeList, 'input']
])(
  '%s search resets page before fetching while pagination retains page',
  async (_, Component: any, api: any, field: any) => {
    const w = wrap(Component)
    await flush()
    const vm: any = w.vm
    api.mockImplementation((params: any) =>
      Promise.resolve({
        data: { code: 1, data: { records: params.page === 1 ? [{ name: 'matching row' }] : [], total: 1 } }
      })
    )
    vm.page = 2
    vm[field] = 'match'
    await w.find('button.normal-btn').trigger('click')
    await flush()
    await vm.$nextTick()
    expect(api).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, name: 'match' }))
    expect(w.text()).toContain('matching row')
    vm.handleCurrentChange(2)
    await flush()
    expect(api).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }))
    w.destroy()
  }
)
