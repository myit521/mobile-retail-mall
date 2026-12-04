import { shallowMount } from '@vue/test-utils'
import StockManage from '@/views/stock/index.vue'
import * as stockApi from '@/api/stock'
const { adjustStock } = stockApi
const transferStock = (stockApi as any).transferStock
const mockSkus = [{ id: 70, label: '默认规格', stock: 6, enabled: 0, isDefault: 1 }, { id: 71, label: '黑色 / 128GB', stock: 4, enabled: 1, isDefault: 0 }]
jest.mock('@/api/product', () => ({
  getProductPage: jest.fn(() => Promise.resolve({ data: { code: 1, data: { records: [], total: 0 } } })),
  queryProductById: jest.fn(() => Promise.resolve({ data: { code: 1, data: { skus: mockSkus } } }))
}))
jest.mock('@/api/stock', () => ({
  adjustStock: jest.fn(() => Promise.resolve({ data: { code: 1 } })),
  transferStock: jest.fn(() => Promise.resolve({ data: { code: 1 } }))
}))
function mountStock() {
  return shallowMount(StockManage, {
    mocks: { $message: { success: jest.fn(), error: jest.fn() } },
    stubs: ['el-tabs', 'el-tab-pane', 'el-input', 'el-button', 'el-dialog', 'el-form', 'el-form-item', 'el-input-number', 'el-select', 'el-option']
  })
}
beforeEach(() => jest.clearAllMocks())
for (const remark of ['', 'correction']) {
  it(`sends selected SKU and backend quantity with remark ${remark}`, async () => {
    const wrapper = mountStock()
    const vm: any = wrapper.vm
    await vm.openAdjust({ id: 42, name: 'item', stock: 10 })
    vm.adjustData.skuId = 71
    vm.adjustData.changeQuantity = -2
    vm.adjustData.remark = remark
    vm.$refs.adjustForm.validate = (cb: any) => cb(true)
    vm.submitAdjust()
    expect(adjustStock).toHaveBeenCalledWith({ productId: 42, skuId: 71, quantity: -2, remark: remark || '手动调整' })
    expect(wrapper.findAll('el-option-stub').wrappers.map(w => w.attributes('label')).join(' ')).toContain('黑色 / 128GB')
    wrapper.destroy()
  })
}
it('changing product clears selected SKU and an empty choice blocks adjustment', async () => {
  const wrapper = mountStock()
  const vm: any = wrapper.vm
  await vm.openAdjust({ id: 42, name: 'item', stock: 10 })
  vm.adjustData.skuId = 71
  await vm.openAdjust({ id: 43, name: 'other', stock: 10 })
  expect(vm.adjustData.skuId).toBeNull()
  vm.$refs.adjustForm.validate = (cb: any) => cb(true)
  vm.submitAdjust()
  expect(adjustStock).not.toHaveBeenCalled()
  wrapper.destroy()
})
it('transfers sibling stock once and refreshes only on success', async () => {
  const wrapper = mountStock()
  const vm: any = wrapper.vm
  await vm.openTransfer({ id: 42, name: 'item', stock: 10 })
  Object.assign(vm.transferData, { fromSkuId: 70, toSkuId: 71, quantity: 4, remark: '分配' })
  const reload = jest.spyOn(vm, 'loadProducts')
  let resolve: any
  ;(transferStock as jest.Mock).mockImplementationOnce(() => new Promise(r => { resolve = r }))
  const pending = vm.submitTransfer()
  vm.submitTransfer()
  expect(transferStock).toHaveBeenCalledTimes(1)
  expect(transferStock).toHaveBeenCalledWith({ productId: 42, fromSkuId: 70, toSkuId: 71, quantity: 4, remark: '分配' })
  expect(reload).not.toHaveBeenCalled()
  resolve({ data: { code: 1 } })
  await pending
  expect(reload).toHaveBeenCalledTimes(1)
  expect(vm.transferVisible).toBe(false)
  wrapper.destroy()
})
for (const network of [false, true]) {
  it(`keeps rejected transfer input and displayed stock intact (${network ? 'network' : 'business'})`, async () => {
    const wrapper = mountStock()
    const vm: any = wrapper.vm
    await vm.openTransfer({ id: 42, name: 'item', stock: 10 })
    Object.assign(vm.transferData, { fromSkuId: 70, toSkuId: 71, quantity: 4, remark: '分配' })
    const reload = jest.spyOn(vm, 'loadProducts')
    ;(transferStock as jest.Mock).mockImplementationOnce(() => network ? Promise.reject(new Error('断网')) : Promise.resolve({ data: { code: 0, msg: '库存不足' } }))
    await vm.submitTransfer()
    expect(vm.transferVisible).toBe(true)
    expect(vm.transferData.quantity).toBe(4)
    expect(vm.inventorySkus.map((s: any) => s.stock)).toEqual([6, 4])
    expect(vm.transferSubmitting).toBe(false)
    expect(reload).not.toHaveBeenCalled()
    wrapper.destroy()
  })
}
