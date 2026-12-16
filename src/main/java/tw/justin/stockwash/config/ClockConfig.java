package tw.justin.stockwash.config;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 台股資料日的判斷一律用這個時鐘，時區固定為台北（Render 主機是 UTC，不能用沒有指定時區的「今天」）。
 * QA 可以用 stockwash.fixed-now 固定時間，先產生第 N 日的清單，再到第 N+1 日看結果。
 */
@Configuration
public class ClockConfig {

    public static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");

    private static final Logger log = LoggerFactory.getLogger(ClockConfig.class);

    @Bean
    public Clock clock(@Value("${stockwash.fixed-now:}") String fixedNow) {
        if (fixedNow.isBlank()) {
            return Clock.system(TAIPEI);
        }
        log.warn("！！！固定時間已啟用：程式認定現在是台北時間 {}。只能用在測試環境，正式環境請移除 STOCKWASH_FIXED_NOW ！！！",
                fixedNow);
        return Clock.fixed(LocalDateTime.parse(fixedNow.trim()).atZone(TAIPEI).toInstant(), TAIPEI);
    }
}
