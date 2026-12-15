package com.xhs.aftersales.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;

@TableName("after_sales_policy")
public class AfterSalesPolicy {
    @TableId(type = IdType.AUTO)
    private Long policyId;
    private String policyCode;
    private String category;
    private String title;
    private String keywords;
    private String content;
    private BigDecimal maxAutoAmount;

    public Long getPolicyId() { return policyId; }
    public void setPolicyId(Long policyId) { this.policyId = policyId; }
    public String getPolicyCode() { return policyCode; }
    public void setPolicyCode(String policyCode) { this.policyCode = policyCode; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getKeywords() { return keywords; }
    public void setKeywords(String keywords) { this.keywords = keywords; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public BigDecimal getMaxAutoAmount() { return maxAutoAmount; }
    public void setMaxAutoAmount(BigDecimal maxAutoAmount) { this.maxAutoAmount = maxAutoAmount; }
}
