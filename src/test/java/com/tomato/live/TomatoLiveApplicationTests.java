package com.tomato.live;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:test;MODE=MySQL")
class TomatoLiveApplicationTests {
 @Test void contextLoads() {}
}
