<!--选择多规格弹层-->
<template>
  <view class="more_norm_pop">
    <view class="title">{{ moreNormDishdata.name }}</view>
    <scroll-view class="items_cont" scroll-y="true" scroll-top="0rpx">
      <view class="item_row">
        <view class="flavor_item">
          <view v-for="sku in visibleSkus" :key="sku.id"
                :class="{ item: true, act: selectedSkuId === sku.id, unavailable: sku.enabled !== 1 || Number(sku.stock) <= 0 }"
                @click="selectSku(sku.id)">
            {{ sku.label }} · ￥{{ Number(sku.price).toFixed(2) }} · 库存 {{ sku.stock }}{{ sku.enabled !== 1 || Number(sku.stock) <= 0 ? '（不可用）' : '' }}
          </view>
        </view>
      </view>
    </scroll-view>
    <view v-if="selectedSku">{{ selectedSku.label }} · 库存：{{ selectedSku.stock }}</view>
    <view class="but_item">
      <view class="price">
        <text class="ico">￥</text>
        {{ selectedSku ? Number(selectedSku.price).toFixed(2) : '--' }}
      </view>
      <view class="active"
        ><view class="dish_card_add" @click="addShop(moreNormDishdata, '普通')"
          >加入清单</view
        ></view
      >
    </view>
    <view class="close" @click="closeMoreNorm(moreNormDishdata)">
      <view class="close_img">×</view>
    </view>
  </view>
</template>
<script>
export default {
  // 获取父级传的数据
  props: {
    // 空页面提示
    moreNormDishdata: {
      type: Object,
      default: () => ({}),
    },
    selectedSkuId: { type: Number, default: null },
    selectedSku: { type: Object, default: null },
  },
  computed: {
    visibleSkus() {
      return (this.moreNormDishdata.skus || []).filter(sku => !(this.moreNormDishdata.requiresSkuChoice && sku.isDefault === 1))
    },
  },
  methods: {
    selectSku(skuId) {
      this.$emit('selectSku', skuId);
    },
    addShop(obj) {
      this.$emit("addShop", obj);
    },
    closeMoreNorm(obj) {
      this.$emit("closeMoreNorm", obj);
    },
  },
};
</script>
<style lang="scss" scoped>
.more_norm_pop {
  width: calc(100vw - 160rpx);
  box-sizing: border-box;
  position: relative;
  top: 50%;
  left: 50%;
  padding: 40rpx;
  transform: translateX(-50%) translateY(-50%);
  background: #fff;
  border-radius: 20rpx;
  .div_big_image {
    width: 100%;
    border-radius: 10rpx;
  }
  .title {
    font-size: 40rpx;
    line-height: 80rpx;
    text-align: center;
    font-weight: bold;
  }
  .items_cont {
    display: flex;
    flex-wrap: wrap;
    margin-left: -14rpx;
    max-height: 50vh;
    .item_row {
      .flavor_name {
        height: 40rpx;
        opacity: 1;
        font-size: 28rpx;
        font-family: PingFangSC, PingFangSC-Regular;
        font-weight: 400;
        text-align: left;
        color: #666666;
        line-height: 40rpx;
        padding-left: 10rpx;
        padding-top: 20rpx;
      }
      .flavor_item {
        display: flex;
        flex-wrap: wrap;
        .item {
          border: 1px solid #b9cdfd;
          border-radius: 12rpx;
          margin: 20rpx 10rpx;
          padding: 0 26rpx;
          height: 60rpx;
          line-height: 60rpx;
          font-family: PingFangSC, PingFangSC-Regular;
          font-weight: 400;
          color: #333333;
        }
        .unavailable {
          opacity: 0.45;
        }
        .act {
          background: #eef4ff;
          border: 1px solid #2f6bff;
          color: #2f6bff;
          font-family: PingFangSC, PingFangSC-Medium;
          font-weight: 500;
        }
      }
    }
  }
  .but_item {
    display: flex;
    position: relative;
    flex: 1;
    padding-left: 10rpx;
    margin: 34rpx 0 -20rpx 0;
    .price {
      text-align: left;
      color: #2f6bff;
      line-height: 88rpx;
      box-sizing: border-box;
      font-size: 48rpx;
      font-family: DIN, DIN-Medium;
      font-weight: 500;
      .ico {
        font-size: 28rpx;
      }
    }
    .active {
      position: absolute;
      right: 0rpx;
      bottom: 20rpx;
      display: flex;
      .dish_add,
      .dish_red {
        display: block;
        width: 72rpx;
        height: 72rpx;
      }
      .dish_number {
        padding: 0 10rpx;
        line-height: 72rpx;
        font-size: 30rpx;
        font-family: PingFangSC, PingFangSC-Medium;
        font-weight: 500;
      }
      .dish_card_add {
        width: 200rpx;
        height: 60rpx;
        line-height: 60rpx;
        text-align: center;
        font-weight: 500;
        font-size: 28rpx;
        opacity: 1;
        background: #2f6bff;
        color: #ffffff;
        border-radius: 30rpx;
      }
    }
  }
}
.close {
  position: absolute;
  bottom: -180rpx;
  left: 50%;
  transform: translateX(-50%);
  .close_img {
    width: 88rpx;
    height: 88rpx;
    border-radius: 44rpx;
    background: rgba(255, 255, 255, 0.18);
    color: #ffffff;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 52rpx;
    font-weight: 300;
  }
}
</style>