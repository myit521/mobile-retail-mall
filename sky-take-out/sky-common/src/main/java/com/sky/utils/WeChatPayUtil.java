package com.sky.utils;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sky.properties.WeChatProperties;
import com.sky.exception.OrderBusinessException;
import com.wechat.pay.contrib.apache.httpclient.WechatPayHttpClientBuilder;
import com.wechat.pay.contrib.apache.httpclient.util.PemUtil;
import org.apache.commons.lang.RandomStringUtils;
import org.apache.http.HttpHeaders;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.FileInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;

/**
 * 微信支付工具类
 */
@Component
public class WeChatPayUtil {

    //微信支付下单接口地址
    public static final String JSAPI = "https://api.mch.weixin.qq.com/v3/pay/transactions/jsapi";

    //申请退款接口地址
    public static final String REFUNDS = "https://api.mch.weixin.qq.com/v3/refund/domestic/refunds";
    private static final String TRANSACTIONS = "https://api.mch.weixin.qq.com/v3/pay/transactions/out-trade-no/";

    @Autowired
    private WeChatProperties weChatProperties;

    /**
     * 获取调用微信接口的客户端工具对象
     *
     * @return
     */
    private CloseableHttpClient getClient() throws IOException {
        try (FileInputStream privateKey = new FileInputStream(weChatProperties.getPrivateKeyFilePath());
             FileInputStream certificate = new FileInputStream(weChatProperties.getWeChatPayCertFilePath())) {
            PrivateKey merchantPrivateKey = PemUtil.loadPrivateKey(privateKey);
            X509Certificate x509Certificate = PemUtil.loadCertificate(certificate);
            WechatPayHttpClientBuilder builder = WechatPayHttpClientBuilder.create()
                    .withMerchant(weChatProperties.getMchid(), weChatProperties.getMchSerialNo(), merchantPrivateKey)
                    .withWechatPay(Arrays.asList(x509Certificate));
            builder.setDefaultRequestConfig(RequestConfig.custom()
                    .setConnectTimeout(5000)
                    .setConnectionRequestTimeout(5000)
                    .setSocketTimeout(10000)
                    .build());
            return builder.build();
        }
    }

    /**
     * 发送post方式请求
     *
     * @param url
     * @param body
     * @return
     */
    private String post(String url, String body) throws Exception {
        HttpPost httpPost = new HttpPost(url);
        httpPost.addHeader(HttpHeaders.ACCEPT, ContentType.APPLICATION_JSON.toString());
        httpPost.addHeader(HttpHeaders.CONTENT_TYPE, ContentType.APPLICATION_JSON.toString());
        httpPost.addHeader("Wechatpay-Serial", weChatProperties.getMchSerialNo());
        httpPost.setEntity(new StringEntity(body, "UTF-8"));

        try (CloseableHttpClient httpClient = getClient();
             CloseableHttpResponse response = httpClient.execute(httpPost)) {
            String bodyAsString = response.getEntity() == null ? "" : EntityUtils.toString(response.getEntity());
            requireSuccess(response.getStatusLine().getStatusCode(), bodyAsString);
            return bodyAsString;
        }
    }

    /**
     * 发送get方式请求
     *
     * @param url
     * @return
     */
    private String get(String url) throws Exception {
        HttpGet httpGet = new HttpGet(url);
        httpGet.addHeader(HttpHeaders.ACCEPT, ContentType.APPLICATION_JSON.toString());
        httpGet.addHeader(HttpHeaders.CONTENT_TYPE, ContentType.APPLICATION_JSON.toString());
        httpGet.addHeader("Wechatpay-Serial", weChatProperties.getMchSerialNo());

        try (CloseableHttpClient httpClient = getClient();
             CloseableHttpResponse response = httpClient.execute(httpGet)) {
            String bodyAsString = response.getEntity() == null ? "" : EntityUtils.toString(response.getEntity());
            requireSuccess(response.getStatusLine().getStatusCode(), bodyAsString);
            return bodyAsString;
        }
    }

    public static int toMinorUnits(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new OrderBusinessException("金额必须为正数且精确到分");
        }
        try {
            return amount.movePointRight(2).intValueExact();
        } catch (ArithmeticException invalidAmount) {
            throw new OrderBusinessException("金额必须精确到分且不超过21474836.47元");
        }
    }

    public static void requireSuccess(int status, String body) throws IOException {
        if (status >= 200 && status < 300) return;
        JSONObject error = null;
        try { error = JSON.parseObject(body); } catch (Exception ignored) { }
        throw new WeChatPayHttpException(status, error == null ? null : error.getString("code"));
    }

    public JSONObject queryTrade(String orderNumber) throws Exception {
        return JSON.parseObject(get(TRANSACTIONS + orderNumber + "?mchid=" + weChatProperties.getMchid()));
    }

    public String merchantId() { return weChatProperties.getMchid(); }

    public String appId() { return weChatProperties.getAppid(); }

    public void closeTrade(String orderNumber) throws Exception {
        JSONObject body = new JSONObject();
        body.put("mchid", weChatProperties.getMchid());
        post(TRANSACTIONS + orderNumber + "/close", body.toJSONString());
    }

    public JSONObject queryRefund(String outRefundNo) throws Exception {
        return JSON.parseObject(get(REFUNDS + "/" + outRefundNo));
    }

    /**
     * jsapi下单
     *
     * @param orderNum    商户订单号
     * @param total       总金额
     * @param description 商品描述
     * @param openid      微信用户的openid
     * @return
     */
    private String jsapi(String orderNum, BigDecimal total, String description, String openid) throws Exception {
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("appid", weChatProperties.getAppid());
        jsonObject.put("mchid", weChatProperties.getMchid());
        jsonObject.put("description", description);
        jsonObject.put("out_trade_no", orderNum);
        jsonObject.put("notify_url", weChatProperties.getNotifyUrl());

        JSONObject amount = new JSONObject();
        amount.put("total", toMinorUnits(total));
        amount.put("currency", "CNY");

        jsonObject.put("amount", amount);

        JSONObject payer = new JSONObject();
        payer.put("openid", openid);

        jsonObject.put("payer", payer);

        String body = jsonObject.toJSONString();
        return post(JSAPI, body);
    }

    /**
     * 小程序支付
     *
     * @param orderNum    商户订单号
     * @param total       金额，单位 元
     * @param description 商品描述
     * @param openid      微信用户的openid
     * @return
     */
    public JSONObject pay(String orderNum, BigDecimal total, String description, String openid) throws Exception {
        toMinorUnits(total);
        //统一下单，生成预支付交易单
        String bodyAsString = jsapi(orderNum, total, description, openid);
        //解析返回结果
        JSONObject jsonObject = JSON.parseObject(bodyAsString);
        System.out.println(jsonObject);

        String prepayId = jsonObject.getString("prepay_id");
        if (prepayId != null) {
            String timeStamp = String.valueOf(System.currentTimeMillis() / 1000);
            String nonceStr = RandomStringUtils.randomNumeric(32);
            ArrayList<Object> list = new ArrayList<>();
            list.add(weChatProperties.getAppid());
            list.add(timeStamp);
            list.add(nonceStr);
            list.add("prepay_id=" + prepayId);
            //二次签名，调起支付需要重新签名
            StringBuilder stringBuilder = new StringBuilder();
            for (Object o : list) {
                stringBuilder.append(o).append("\n");
            }
            String signMessage = stringBuilder.toString();
            byte[] message = signMessage.getBytes();

            Signature signature = Signature.getInstance("SHA256withRSA");
            try (FileInputStream privateKey = new FileInputStream(weChatProperties.getPrivateKeyFilePath())) {
                signature.initSign(PemUtil.loadPrivateKey(privateKey));
            }
            signature.update(message);
            String packageSign = Base64.getEncoder().encodeToString(signature.sign());

            //构造数据给微信小程序，用于调起微信支付
            JSONObject jo = new JSONObject();
            jo.put("timeStamp", timeStamp);
            jo.put("nonceStr", nonceStr);
            jo.put("package", "prepay_id=" + prepayId);
            jo.put("signType", "RSA");
            jo.put("paySign", packageSign);

            return jo;
        }
        return jsonObject;
    }

    /**
     * 申请退款
     *
     * @param outTradeNo    商户订单号
     * @param outRefundNo   商户退款单号
     * @param refund        退款金额
     * @param total         原订单金额
     * @return
     */
    public String refund(String outTradeNo, String outRefundNo, BigDecimal refund, BigDecimal total) throws Exception {
        int refundMinor = toMinorUnits(refund);
        int totalMinor = toMinorUnits(total);
        if (refundMinor > totalMinor) throw new OrderBusinessException("退款金额不能超过订单金额");
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("out_trade_no", outTradeNo);
        jsonObject.put("out_refund_no", outRefundNo);

        JSONObject amount = new JSONObject();
        amount.put("refund", refundMinor);
        amount.put("total", totalMinor);
        amount.put("currency", "CNY");

        jsonObject.put("amount", amount);
        jsonObject.put("notify_url", weChatProperties.getRefundNotifyUrl());

        String body = jsonObject.toJSONString();

        //调用申请退款接口
        return post(REFUNDS, body);
    }
}
