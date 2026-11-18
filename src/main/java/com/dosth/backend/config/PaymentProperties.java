package com.dosth.backend.config;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "payment")
public class PaymentProperties {

    private Gateway gateway = new Gateway();
    private Razorpay razorpay = new Razorpay();
    private Mock mock = new Mock();
    private Commission commission = new Commission();
    private Fee fee = new Fee();

    public Gateway getGateway() {
        return gateway;
    }

    public void setGateway(Gateway gateway) {
        this.gateway = gateway;
    }

    public Razorpay getRazorpay() {
        return razorpay;
    }

    public void setRazorpay(Razorpay razorpay) {
        this.razorpay = razorpay;
    }

    public Mock getMock() {
        return mock;
    }

    public void setMock(Mock mock) {
        this.mock = mock;
    }

    public Commission getCommission() {
        return commission;
    }

    public void setCommission(Commission commission) {
        this.commission = commission;
    }

    public Fee getFee() {
        return fee;
    }

    public void setFee(Fee fee) {
        this.fee = fee;
    }

    public static class Gateway {
        private String provider = "mock";
        private String currency = "INR";

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public String getCurrency() {
            return currency;
        }

        public void setCurrency(String currency) {
            this.currency = currency;
        }
    }

    public static class Razorpay {
        private String keyId = "";
        private String keySecret = "";
        private String webhookSecret = "";
        private String baseUrl = "https://api.razorpay.com/v1";
        private int connectTimeoutMs = 3000;
        private int readTimeoutMs = 8000;

        public String getKeyId() {
            return keyId;
        }

        public void setKeyId(String keyId) {
            this.keyId = keyId;
        }

        public String getKeySecret() {
            return keySecret;
        }

        public void setKeySecret(String keySecret) {
            this.keySecret = keySecret;
        }

        public String getWebhookSecret() {
            return webhookSecret;
        }

        public void setWebhookSecret(String webhookSecret) {
            this.webhookSecret = webhookSecret;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }
    }

    public static class Mock {
        private String webhookSecret = "dosth_mock_webhook_secret_dev_only";

        public String getWebhookSecret() {
            return webhookSecret;
        }

        public void setWebhookSecret(String webhookSecret) {
            this.webhookSecret = webhookSecret;
        }
    }

    public static class Commission {
        private BigDecimal defaultPercent = new BigDecimal("10.00");

        public BigDecimal getDefaultPercent() {
            return defaultPercent;
        }

        public void setDefaultPercent(BigDecimal defaultPercent) {
            this.defaultPercent = defaultPercent;
        }
    }

    public static class Fee {
        private BigDecimal estimatePercent = new BigDecimal("2.00");
        private BigDecimal gstPercentOnFee = new BigDecimal("18.00");

        public BigDecimal getEstimatePercent() {
            return estimatePercent;
        }

        public void setEstimatePercent(BigDecimal estimatePercent) {
            this.estimatePercent = estimatePercent;
        }

        public BigDecimal getGstPercentOnFee() {
            return gstPercentOnFee;
        }

        public void setGstPercentOnFee(BigDecimal gstPercentOnFee) {
            this.gstPercentOnFee = gstPercentOnFee;
        }
    }
}
