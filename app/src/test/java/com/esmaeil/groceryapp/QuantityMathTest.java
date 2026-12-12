package com.esmaeil.groceryapp;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import java.math.BigDecimal;
import org.junit.Test;
public class QuantityMathTest {
 @Test public void fractionalQuantityUsesSixDecimalPlaces(){
  assertEquals(1250000L,QuantityMath.toScaled(new BigDecimal("1.25")));
  assertEquals(new BigDecimal("1.250000"),QuantityMath.fromScaled(1250000L));
 }
 @Test public void convertsFractionalPacksToBaseUnits(){
  assertEquals(2500000L,QuantityMath.convertToBase(500000L,5000000L));
 }
 @Test public void refusesNegativeStock(){
  try{QuantityMath.subtractStock(900000L,1000000L);fail("negative stock accepted");}
  catch(IllegalStateException expected){assertEquals("الكمية المطلوبة تتجاوز المخزون المتاح",expected.getMessage());}
 }
 @Test public void permitsExactStockConsumption(){assertEquals(0L,QuantityMath.subtractStock(1500000L,1500000L));}
}