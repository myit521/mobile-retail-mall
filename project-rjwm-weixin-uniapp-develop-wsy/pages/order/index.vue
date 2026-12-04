<!--确认信息-->
<template>
  <view>
    <!-- 导航 -->
    <uni-nav-bar
      @clickLeft="goBack"
      left-icon="back"
      leftIcon="arrowleft"
      title="确认信息"
      statusBar="true"
      fixed="true"
      color="#ffffff"
      backgroundColor="#333333"
    ></uni-nav-bar>
    <!-- end -->
    <view class="order_content">
      <view class="order_content_box">
        <view v-if="previewLoading">正在加载结算信息…</view>
        <view v-if="previewError">
          <text>{{ previewError }}</text>
          <button @click="loadPreview" :disabled="previewLoading || submitting || submitted">重新确认</button>
        </view>
        <view v-if="submitted">
          <text>订单已创建，待付款</text>
          <button @click="goCreatedOrder">查看订单详情</button>
        </view>
        <view>订单创建后为待付款，支付功能暂未开放</view>
        <!-- 订单明细 -->
        <view class="order_list_cont">
          <!-- 商品详情 -->
          <product-detail
            :orderDataes="orderDataes"
            :showDisplay.sync="showDisplay"
            :orderDishNumber="orderDishNumber"
            :orderListDataes="orderListDataes"
            :orderDishPrice="orderDishPrice"
          ></product-detail>
          <!-- end -->
          <view class="boxPad">
            <!-- 备注信息 -->
            <order-remark :remark="remark" @goRemark="goRemark"></order-remark>
            <!-- end -->
          </view>
        </view>
        <!-- end -->
      </view>
      <!-- 底部汇总 -->
      <view class="footer_order_buttom order_form">
        <view class="order_number order_number_placeholder active">
          <view class="order_number_icon_text">单</view>
          <view class="order_dish_num"> {{ orderDishNumber }} </view>
        </view>
        <view class="order_price">
          <text class="ico">￥ </text> {{ Number(orderDishPrice || 0).toFixed(2) }}
        </view>
        <view class="order_but">
          <button class="order_but_rit" :class="{ 'disabled-btn': previewLoading || !preview || submitting || submitted }"
            :disabled="previewLoading || !preview || submitting || submitted" @click="submitOrder">
            {{ submitting ? '提交中…' : '提交订单' }}
          </button>
        </view>
      </view>
      <!-- end -->
    </view>
  </view>
</template>
<script src="./index.js"></script>
<style src="./../common/Navbar/navbar.scss" lang="scss" scoped></style>
<style src="./style.scss" lang="scss" scoped></style>
<style scoped>
.disabled-btn {
  opacity: 0.5;
}
</style>
