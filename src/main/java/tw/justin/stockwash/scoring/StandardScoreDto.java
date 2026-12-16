package tw.justin.stockwash.scoring;

import java.time.LocalDate;
import java.util.List;

/** 單一標的的短/中/長期綜合評分結果。dataDate 是計算用到的最新日線日期，沒有日線時為 null。 */
public record StandardScoreDto(String code, String market, List<HorizonScore> horizons, LocalDate dataDate) {
}
