package com.xhs.aftersales.agent.tools;

import com.xhs.aftersales.domain.enums.RiskLevel;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ToolRisk {
    RiskLevel value();
}
