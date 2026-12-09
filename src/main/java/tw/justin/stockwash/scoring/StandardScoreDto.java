package tw.justin.stockwash.scoring;

import java.util.List;

/** 單一標的的短/中/長期綜合評分結果。 */
public record StandardScoreDto(String code, String market, List<HorizonScore> horizons) {
}
