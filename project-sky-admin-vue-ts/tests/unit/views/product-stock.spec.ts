import { shallowMount } from '@vue/test-utils'
import AddProduct from '@/views/product/addProduct.vue'
import { addProduct, editProduct } from '@/api/product'

jest.mock('@/api/product', () => ({
  getCategoryListForProduct: jest.fn(() => Promise.resolve({ data: { code: 1, data: [] } })),
  queryProductById: jest.fn(() => Promise.resolve({ data: { code: 1, data: { id: 42, stock: 10, price: 1, skus: [{ id: 70, label: '默认规格', price: 0, stock: 7, enabled: 0, isDefault: 1 }, { id: 71, label: '黑色 / 128GB', price: '99.90', stock: 3, enabled: 1, isDefault: 0 }] } } })),
  addProduct: jest.fn(() => Promise.resolve({ data: { code: 1 } })),
  editProduct: jest.fn(() => Promise.resolve({ data: { code: 1 } }))
}))
jest.mock('@/api/phoneModel', () => ({ getPhoneModelList: jest.fn(() => Promise.resolve({ data: { code: 1, data: [] } })) }))
jest.mock('@/api/productLocation', () => ({
  getProductLocationById: jest.fn(() => Promise.resolve({ data: { code: 1 } })),
  setProductLocation: jest.fn()
}))

const mountForm = (id?: number) => shallowMount(AddProduct, {
  mocks: {
    $route: { query: { id } },
    $router: { push: jest.fn() },
    $message: { success: jest.fn(), error: jest.fn() }
  },
  stubs: ['el-form', 'el-form-item', 'el-input', 'el-input-number', 'el-select', 'el-option', 'el-button', 'router-link', 'el-checkbox']
})

beforeEach(() => jest.clearAllMocks())

it('shows existing stock read only and points edits to stock management', async () => {
  const wrapper = mountForm(42)
  await wrapper.vm.$nextTick()
  const stockInput = wrapper.findAll('el-input-number-stub').at(0)
  expect(stockInput.attributes('disabled')).toBe('true')
  expect(wrapper.text()).toContain('库存调整')
  expect(wrapper.find('router-link-stub').attributes('to')).toBe('/stock')
  wrapper.destroy()
})

it('omits stale stock from product edits while retaining initial stock on creation', () => {
  for (const id of [42, undefined]) {
    const wrapper = mountForm(id)
    const vm: any = wrapper.vm
    vm.ruleForm = { id, name: '商品', image: 'item.png', price: '1', stock: 10 }
    vm.$refs.ruleForm.validate = (callback: (valid: boolean) => void) => callback(true)
    vm.submitForm('ruleForm', null)
    if (id) {
      expect(editProduct).toHaveBeenCalled()
      expect((editProduct as jest.Mock).mock.calls[0][0]).not.toHaveProperty('stock')
    } else {
      expect(addProduct).toHaveBeenCalledWith(expect.objectContaining({ stock: 10 }))
      expect(wrapper.findAll('el-input-number-stub').at(0).attributes('disabled')).toBeUndefined()
    }
    wrapper.destroy()
  }
})


it('sends stable SKU edits without stock or initialStock', async () => {
  const wrapper = mountForm(42)
  await wrapper.vm.$nextTick()
  const vm: any = wrapper.vm
  vm.ruleForm = { id: 42, name: 'phone', image: 'item.png', price: '99.90', stock: 10,
    skus: [{ id: 71, label: '黑色 / 128GB', price: '99.90', stock: 3, initialStock: 99, enabled: 1 }] }
  vm.$refs.ruleForm.validate = (callback: (valid: boolean) => void) => callback(true)
  vm.submitForm('ruleForm', null)
  expect(editProduct).toHaveBeenCalledWith(expect.objectContaining({
    skus: [{ id: 71, label: '黑色 / 128GB', price: '99.90', enabled: 1 }]
  }))
  expect((editProduct as jest.Mock).mock.calls[0][0]).not.toHaveProperty('stock')
  wrapper.destroy()
})

it('creates explicit combinations with decimal strings and separate initial stock', () => {
  const wrapper = mountForm()
  const vm: any = wrapper.vm
  vm.ruleForm.image = 'item.png'
  vm.ruleForm.price = '99.90'
  vm.ruleForm.skus = [
    { label: ' 黑色 / 128GB ', price: '99.90', initialStock: 3, enabled: 1 },
    { label: '白色 / 256GB', price: '129.90', initialStock: 7, enabled: 1 }
  ]
  vm.$refs.ruleForm.validate = (callback: (valid: boolean) => void) => callback(true)
  vm.submitForm('ruleForm', null)
  expect(addProduct).toHaveBeenCalledWith(expect.objectContaining({ skus: [
    { label: '黑色 / 128GB', price: '99.90', initialStock: 3, enabled: 1 },
    { label: '白色 / 256GB', price: '129.90', initialStock: 7, enabled: 1 }
  ] }))
  wrapper.destroy()
})

it('retains all loaded IDs including disabled default and adds existing-product SKU without inventory', async () => {
  const wrapper = mountForm(42)
  await wrapper.vm.$nextTick()
  const vm: any = wrapper.vm
  expect(vm.ruleForm.skus.map((s: any) => s.id)).toEqual([70, 71])
  vm.ruleForm.image = 'item.png'
  vm.ruleForm.skus[1].enabled = 0
  vm.addSku()
  Object.assign(vm.ruleForm.skus[2], { label: '白色 / 256GB', price: '129.90', initialStock: 99 })
  vm.$refs.ruleForm.validate = (callback: (valid: boolean) => void) => callback(true)
  vm.submitForm('ruleForm', null)
  const rows = (editProduct as jest.Mock).mock.calls[0][0].skus
  expect(rows).toEqual([
    { id: 70, label: '默认规格', price: '0', enabled: 0 },
    { id: 71, label: '黑色 / 128GB', price: '99.90', enabled: 0 },
    { label: '白色 / 256GB', price: '129.90', enabled: 1 }
  ])
  expect(wrapper.findAll('el-checkbox-stub').at(0).attributes('disabled')).toBe('true')
  wrapper.destroy()
})
