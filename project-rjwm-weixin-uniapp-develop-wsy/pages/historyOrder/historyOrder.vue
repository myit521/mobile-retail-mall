<!--历史记录-->
<template>
  <view class="history_order">
    <uni-nav-bar @clickLeft="goBack" left-icon="back" leftIcon="arrowleft" title="历史订单" statusBar="true" fixed="true"
      color="#ffffff" backgroundColor="#2F6BFF"></uni-nav-bar>
    <!-- 根据scrollinto和:id="'tab'+index"切换下方轮播 -->
    <scroll-view scroll-x class="scroll-row" :scroll-into-view="scrollinto" :scroll-with-animation="true" enable-flex>
      <view v-for="(item, index) in tabBars" :key="index" :id="'tab' + index" class="scroll-row-item"
        @click="changeTab(index)">
        <view :class="tabIndex == index ? 'scroll-row-item-act' : ''"><text class="line"></text>{{ item }}</view>
      </view>
    </scroll-view>
    <!--  滑块内容 对应的是顶部选项卡的切换 :current="tabIndex"  设置的是y方向上可以滚动-->
    <swiper :current="tabIndex" @change="onChangeSwiperTab" :style="{ height: scrollH + 'px' }">
      <swiper-item v-for="(item, index) in tabBars" :key="index">
        <!-- 垂直滚动区域  scroll和swiper的高度都要给且是一样的高度-->
        <scroll-view scroll-y="true" :style="{ height: scrollH + 'px' }" @scrolltolower="lower">
          <!-- 可垂直滚动区域 显示真正内容-->
          <view class="main recent_orders" v-if="recentOrdersList && recentOrdersList.length > 0">
            <!-- 历史订单列表 -->
            <view class="box order_lists" v-for="(item, index) in recentOrdersList" :key="index" :class="{
              'item-last': Number(index) + 1 === recentOrdersList.length,
            }">
              <!-- 时间和订单状态 -->
              <view class="date_type">
                <!-- 时间 -->
                <text class="time">{{ item.orderTime }}</text>
                <!-- 订单状态 -->
                <text class="type status" :class="{ status: item.status == 2 }">{{
                  statusWord(item.status)
                }}</text>
              </view>
              <!-- 商品内容 -->
              <view class="orderBox" @click="goDetail(item.id)">
                <view class="food_num">
                  <scroll-view scroll-x="true" class="pic" style="width: 100%; overflow: hidden; white-space: nowrap">
                    <view class="food_num_item" v-for="(num, y) in item.orderDetailList" :key="y">
                      <view class="img">
                        <image :src="num.image || '/static/imgDefault.png'" @error="handleImageError(num)"></image>
                      </view>
                      <view class="food">{{ num.name }}</view>
                      <view class="food" v-if="num.specInfo">{{ num.specInfo }}</view>
                      <view class="food">￥{{ Number(num.amount || 0).toFixed(2) }}</view>
                    </view>
                  </scroll-view>
                </view>
                <!-- 商品数量及金额 -->
                <view class="numAndAum">
                  <view><text>￥{{ item.amount.toFixed(2) }}</text></view>
                  <view><text>共{{ numes(item.orderDetailList).count }}件</text></view>
                </view>
              </view>
              <view class="againBtn">
                <button class="new_btn" type="default" @click="oneMoreOrder(item.id)">
                  再来一单
                </button>
                <button class="new_btn btn disabled-btn" type="default"
                  v-if="item.status === 1 && getOvertime(item.orderTime) > 0"
                  disabled>
                  暂未开放支付功能
                </button>
              </view>
            </view>
          </view>
        </scroll-view>
      </swiper-item>
    </swiper>
    <uni-popup ref="commonPopup" class="comPopupBox">
      <view class="popup-content">
        <view class="text">{{ textTip }}</view>
        <view class="btn" v-if="showConfirm">
          <view @click="closePopup">确认</view>
        </view>
      </view>
    </uni-popup>
  </view>
</template>

<script>
import {
  getOrderPage,
  repetitionOrder,
  delShoppingCart
} from "../api/api.js";
import Empty from "@/components/empty/empty";
import { statusWord, getOvertime } from "@/utils/index.js";
export default {
  components: {
    Empty,
  },
  data() {
    return {
      recentOrdersList: [],
      listGeneration: 0,
      listLoading: false,
      pageInfo: {
        page: 1,
        pageSize: 10,
        total: 0,
      },
      status: "",
      loadingType: 0,
      showTitle: false,
      scrollinto: "tab0",
      scrollH: 0,
      tabIndex: 0,
      tabBars: ["全部订单", "未完成", "已取消"],
      // 状态对应的接口和参数
      urlMap: {
        0: {
          fn: getOrderPage,
          key: "status",
        },
        1: {
          fn: getOrderPage,
          key: "status",
        },
        2: {
          fn: getOrderPage,
          key: "status",
        },
      },
      textTip: "",
      showConfirm: false,
      isEmpty: false,
    };
  },
  onLoad() {
    this.getList();
  },
  onUnload() {
    this.showTitle = false;
  },
  onReady() {
    uni.getSystemInfo({
      success: (res) => {
        this.scrollH = res.windowHeight - uni.upx2px(100);
      },
    });
  },
  onPullDownRefresh() {
    this.pageInfo.page = 1;
    this.loadingType = 0;
    this.recentOrdersList = [];
    this.finished = false;
    this.getList();
    uni.stopPullDownRefresh();
    this.showTitle = true;
  },
  onReachBottom() {
    if (!this.listLoading && this.recentOrdersList.length < Number(this.pageInfo.total)) {
      this.pageInfo.page++;
      this.loadingStatus = "loading";
      this.getList(this.status);
      this.showTitle = true;
    }
  },
  methods: {
    handleImageError(obj) {
      if (obj && obj.image !== '/static/imgDefault.png') {
        this.$set(obj, 'image', '/static/imgDefault.png')
      }
    },
    numes(list) {
      let count = 0;
      let total = 0;
      list.length > 0 &&
        list.forEach((obj) => {
          count += Number(obj.number);
          total += Number(obj.number) * Number(obj.amount);
        });
      return { count: count, total: total };
    },
    statusWord(status) {
      return statusWord(status);
    },
    getOvertime(time) {
      return getOvertime(time);
    },
    // 获取历史订单列表
    getList() {
      const page = this.pageInfo.page;
      if (page === 1) {
        this.listGeneration++;
        this.pageInfo.total = 0;
      } else if (this.listLoading) {
        return;
      }
      const generation = this.listGeneration;
      this.listLoading = true;
      const key = this.urlMap[this.tabIndex].key;
      const fn = this.urlMap[this.tabIndex].fn;
      const params = {
        pageSize: 10,
        page,
      };
      params[key] = this[key]
      uni.showLoading({ title: "加载中", mask: true });
      return fn(params).then((res) => {
        if (generation !== this.listGeneration) {
          return;
        }
        if (res.code === 1) {
          const records = Array.isArray(res.data.records)
            ? res.data.records.map((record) => ({
                ...record,
                orderDetailList: Array.isArray(record.orderDetailList)
                  ? record.orderDetailList.map((detail) => ({
                      ...detail,
                      image:
                        !detail.image ||
                        (typeof detail.image === 'string' &&
                          (!detail.image.trim() ||
                            detail.image.trim().indexOf('/pages/') === 0 ||
                            detail.image.trim().indexOf('pages/') === 0 ||
                            (detail.image.trim().indexOf('/') === 0 &&
                              detail.image.trim().indexOf('/static/') !== 0)))
                          ? '/static/imgDefault.png'
                          : detail.image,
                    }))
                  : [],
              }))
            : [];
          this.recentOrdersList = this.recentOrdersList.concat(records);
          this.pageInfo.total = res.data.total;
          this.isEmpty = true;
        }
      }).finally(() => {
        if (generation === this.listGeneration) {
          this.listLoading = false;
          uni.hideLoading();
        }
      });
    },
    // 再来一单
    async oneMoreOrder(id) {
      // 先清空购物车
      await delShoppingCart();
      repetitionOrder(id).then((res) => {
        if (res.code === 1) {
          uni.switchTab({
            url: "/pages/index/index",
          });
        }
      });
    },
    // tab选项卡切换轮播
    changeTab(index) {
      // 点击的还是当前数据的时候直接return
      if (this.tabIndex == index) {
        return;
      }
      this.tabIndex = index;
      if (index === 1) {
        // 未完成
        this.status = 1;
      } else if (index === 2) {
        // 已取消
        this.status = 6;
      } else {
        // 全部
        this.status = "";
      }
      this.pageInfo.page = 1;
      this.recentOrdersList = [];
      this.getList();
      // 滑动
      this.scrollinto = "tab" + index;
    },
    onChangeSwiperTab(e) {
      this.changeTab(e.detail.current);
    },
    dataAdd() {
      if (this.listLoading) {
        return;
      }
      const pages = Math.ceil(this.pageInfo.total / 10); //计算总页数
      if (this.pageInfo.page >= pages) {
        this.loadingText = "没有更多了";
        this.loading = true;
      } else {
        this.pageInfo.page++;
        this.getList();
      }
    },

    lower() {
      this.loadingText = "数据加载中...";
      this.loading = true;
      this.dataAdd();
    },
    // 去详情页面
    goDetail(id) {
      uni.navigateTo({ url: "/pages/details/index?orderId=" + id });
    },
    // 关闭弹层
    closePopup(type) {
      this.$refs.commonPopup.close(type);
    },
    // 返回我的
    goBack() {
      const pages = getCurrentPages();
      if (pages.length > 1) {
        uni.navigateBack({
          delta: 1,
        });
        return;
      }
      uni.switchTab({
        url: "/pages/my/my",
      });
    },
  },
};
</script>

<style lang="scss" scoped>
.history_order {
  height: 100%;

  .recent_orders {
    padding-top: 8rpx;
  }
}

.scroll-row {
  height: 88rpx;
  line-height: 88rpx;
  background-color: #fff;
  padding: 0 30rpx;
  box-shadow: 0 2px 4px 0 rgba(0, 0, 0, 0.06);
  width: 100vw;
  box-sizing: border-box;
  flex-wrap: nowrap;
  overflow: auto;
  display: flex;
}

.scroll-row-item {
  margin-right: 88rpx;
  color: #666;
  display: inline-block;
  font-size: 28rpx;
  flex-shrink: 0;
}

.scroll-row-item-act {
  color: #333;
  position: relative;
  font-weight: 600;

  .line {
    width: 32rpx;
    height: 8rpx;
    display: block;
    background: #2f6bff;
    border-radius: 8rpx;
    transform: translate(-50%, -50%);
    position: absolute;
    bottom: -4rpx;
    left: 50%;
  }
}
  .disabled-btn {
    opacity: 0.5;
  }
</style>
