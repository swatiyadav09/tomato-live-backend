package com.tomato.live;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.util.UUID;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:test;MODE=MySQL")
@AutoConfigureMockMvc
class TomatoLiveApplicationTests {
 @Autowired MockMvc mvc;
 @Autowired JwtService jwt;

 private MockHttpServletRequestBuilder json(String url,String body){
  return post(url).header("Authorization","Bearer "+jwt.create("tester","ADMIN")).contentType("application/json").content(body);
 }
 private String run(MockHttpServletRequestBuilder req,int status) throws Exception{
  return mvc.perform(req).andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
 }

 @Test void fullOrderFlow() throws Exception{
  String rider="R-"+UUID.randomUUID();
  run(json("/api/eval/actors","{\"id\":\""+rider+"\",\"name\":\"Rider\"}"),200);
  String id=JsonPath.read(run(json("/api/orders","{\"customerId\":\"C1\",\"restaurantId\":\"R1\",\"total\":250}")
   .header("Idempotency-Key","k1"),201),"$.id");
  String url="/api/orders/"+id+"/status";
  run(json(url,"{\"status\":\"ACCEPTED\"}"),200);
  run(json(url,"{\"status\":\"READY\"}"),200);
  String offers=run(get("/api/riders/"+rider+"/offers").header("Authorization","Bearer "+jwt.create("t","RIDER")),200);
  String offer=JsonPath.read(offers,"$[0].offerId");
  run(json("/api/riders/"+rider+"/offers/"+offer+"/accept",""),200);
  run(json(url,"{\"status\":\"PICKED_UP\"}"),200);
  run(json(url,"{\"status\":\"DELIVERED\"}"),200);
  run(json(url,"{\"status\":\"CANCELLED\"}"),409);
 }
 @Test void errorCodes() throws Exception{
  run(get("/api/orders"),401);
  run(json("/api/orders","{}"),400);
  run(json("/api/orders/missing/status","{\"status\":\"ACCEPTED\"}"),404);
 }
}
