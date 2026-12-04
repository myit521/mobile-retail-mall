import {
	mapState,
	mapMutations,
} from 'vuex'
import ProductDetail from "./components/dishDetail.vue" //商品明细
import OrderRemark from "./components/dishInfo.vue" //订单补充信息
import { previewOrder, submitOrderSubmit } from '../api/api.js'
export default {
	data() {
		return {
			orderDishPrice: 0,
			preview: null,
			previewLoading: false,
			previewError: '',
			previewVersion: 0,
			pageUnloaded: false,
			previewCartIds: [],
			submitting: false,
			submitted: false,
			createdOrderId: null,
			remark: '',//备注
			// 已选商品数量
			orderDishNumber: 0,
			showDisplay: false,//是否显示更多收起
		}
	},
	computed: {
		// 商品数据
		orderListDataes: function () {
			return this.preview ? this.preview.items : []
		},
		// 商品数据
		orderDataes: function () {
			const normalizeImage = (image) => {
				if (!image || typeof image !== 'string') {
					return '/static/imgDefault.png'
				}
				const value = image.trim()
				if (!value || value.indexOf('/pages/') === 0 || value.indexOf('pages/') === 0) {
					return '/static/imgDefault.png'
				}
				if (value.indexOf('http://') === 0 || value.indexOf('https://') === 0) {
					return value
				}
				if (value.indexOf('/') === 0) {
					return '/static/imgDefault.png'
				}
				return value
			}
			const sourceList = Array.isArray(this.orderListDataes)
				? this.orderListDataes.map((item) => ({
					...item,
					image: normalizeImage(item.image),
				}))
				: []
			let testList = []
			if (this.showDisplay === false) {
				if (sourceList.length > 3) {
					for (var i = 0; i < 3; i++) {
						testList.push(sourceList[i])
					}
				} else {
					testList = sourceList
				}
				return testList
			} else {
				return sourceList
			}
		}
	},
	components: {
		ProductDetail,
		OrderRemark
	},
	onLoad() {
		this.remark = this.remarkData()
		this.loadPreview()
	},
	onUnload() {
		this.pageUnloaded = true
		this.previewVersion++
		this.preview = null
		this.previewCartIds = []
		this.previewLoading = false
	},
	methods: {
		...mapState(['checkoutCartIds', 'remarkData']),
		...mapMutations(['setRemark', 'setCheckoutCartIds']),
		async loadPreview() {
			if (this.pageUnloaded || this.submitting || this.submitted) return
			const version = ++this.previewVersion
			const ids = this.checkoutCartIds().slice()
			this.preview = null
			this.previewCartIds = []
			this.orderDishPrice = this.orderDishNumber = 0
			this.previewError = ''
			this.previewLoading = true
			try {
				if (!ids.length) throw new Error('请先选择商品')
				const response = await previewOrder({ cartIds: ids })
				if (version !== this.previewVersion) return
				if (response.code !== 1) throw new Error(response.msg || '结算信息加载失败')
				this.preview = response.data
				this.previewCartIds = ids
				this.orderDishPrice = response.data.amount
				this.orderDishNumber = response.data.totalCount
			} catch (error) {
				if (version === this.previewVersion) this.previewError = error.message || error.msg || (error.data && error.data.msg) || '结算信息加载失败'
			} finally {
				if (version === this.previewVersion) this.previewLoading = false
			}
		},
		async submitOrder() {
			if (this.pageUnloaded || this.previewLoading || !this.preview || this.submitting || this.submitted) return
			this.submitting = true
			try {
				const response = await submitOrderSubmit({
					cartIds: this.previewCartIds.slice(),
					amount: this.preview.amount,
					payMethod: 1,
					remark: this.remark,
				})
				if (response.code === 1) {
					this.submitted = true
					this.createdOrderId = response.data.id
				}
				if (this.pageUnloaded) return
				if (response.code !== 1) throw new Error(response.msg || '订单创建失败，请重新确认')
				this.setCheckoutCartIds([])
				this.goCreatedOrder()
			} catch (error) {
				if (this.pageUnloaded) return
				if (!this.submitted) {
					this.previewVersion++
					this.preview = null
					this.previewCartIds = []
					this.orderDishPrice = this.orderDishNumber = 0
					this.previewError = error.message || error.msg || (error.data && error.data.msg) || '订单创建失败，请重新确认'
				}
				uni.showToast({ title: this.submitted ? '订单已创建，请查看订单详情' : this.previewError, icon: 'none' })
			} finally {
				if (!this.pageUnloaded) this.submitting = false
			}
		},
		goCreatedOrder() {
			if (this.pageUnloaded || !this.createdOrderId) return
			uni.redirectTo({
				url: `/pages/details/index?orderId=${this.createdOrderId}`,
				fail: () => {
					if (!this.pageUnloaded) uni.showToast({ title: '订单已创建，请重试查看详情', icon: 'none' })
				},
			})
		},
		// 返回上一级
		goBack() {
			// 尝试返回，如果没有历史记录则跳转到首页
			uni.navigateBack({
				delta: 1,
				fail: () => {
					uni.switchTab({
						url: '/pages/home/index'
					})
				}
			})
		},
		// 进入备注页
		goRemark() {
			if (this.pageUnloaded || this.submitting || this.submitted) return
			this.setRemark(this.remark)
			uni.redirectTo({
				url: '/pages/remark/index'
			})
		},
	}
}
