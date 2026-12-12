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
 @Test public void rejectsScaledQuantityOverflow(){
  try{QuantityMath.toScaled(new BigDecimal("9223372036854.775808"));fail("overflow accepted");}
  catch(ArithmeticException expected){/* exact conversion must reject overflow */}
 }
 @Test public void rejectsUnitConversionOverflow(){
  try{QuantityMath.convertToBase(Long.MAX_VALUE,2000000L);fail("overflow accepted");}
  catch(ArithmeticException expected){/* exact conversion must reject overflow */}
 }
}