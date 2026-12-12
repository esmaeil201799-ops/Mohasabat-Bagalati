package com.esmaeil.groceryapp;
import java.math.BigDecimal;
import java.math.RoundingMode;
public final class QuantityMath {
 public static final long SCALE=1_000_000L;
 private QuantityMath(){}
 public static long toScaled(BigDecimal value){
  if(value==null||value.signum()<0) throw new IllegalArgumentException("الكمية يجب أن تكون غير سالبة");
  return value.multiply(BigDecimal.valueOf(SCALE)).setScale(0,RoundingMode.HALF_UP).longValueExact();
 }
 public static BigDecimal fromScaled(long value){
  return BigDecimal.valueOf(value).divide(BigDecimal.valueOf(SCALE),6,RoundingMode.UNNECESSARY);
 }
 public static long convertToBase(long enteredScaled,long factorScaled){
  if(enteredScaled<0||factorScaled<=0) throw new IllegalArgumentException("الكمية ومعامل التحويل غير صالحين");
  return BigDecimal.valueOf(enteredScaled).multiply(BigDecimal.valueOf(factorScaled))
   .divide(BigDecimal.valueOf(SCALE),0,RoundingMode.HALF_UP).longValueExact();
 }
 public static long subtractStock(long available,long requested){
  if(available<0||requested<=0||requested>available) throw new IllegalStateException("الكمية المطلوبة تتجاوز المخزون المتاح");
  return Math.subtractExact(available,requested);
 }
}