package tw.justin.stockwash;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// 用記憶體資料庫，不要動到本機開發用的 ./data/stockwash
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:context", "stockwash.scheduler.enabled=false" })
class StockwashBackendApplicationTests {

	@Test
	void contextLoads() {
	}

}
