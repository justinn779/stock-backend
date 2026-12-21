package tw.justin.stockwash.signal;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.persistence.CleanQuote;
import tw.justin.stockwash.persistence.CleanQuoteRepository;
import tw.justin.stockwash.persistence.Recommendation;
import tw.justin.stockwash.persistence.RecommendationRepository;
import tw.justin.stockwash.persistence.SignalEntity;
import tw.justin.stockwash.persistence.SignalEntityRepository;

/**
 * 訊號引擎的進入點：拿清洗後報價歷史、跑三層策略、彙總成最終建議，全部存進 DB。
 */
@Service
public class SignalEngineService {

    private static final Logger log = LoggerFactory.getLogger(SignalEngineService.class);

    private final CleanQuoteRepository cleanQuoteRepository;
    private final SignalEntityRepository signalEntityRepository;
    private final RecommendationRepository recommendationRepository;
    private final TechnicalIndicatorStrategy technicalIndicatorStrategy;
    private final QuantScoringStrategy quantScoringStrategy;
    private final CrossSourceAnomalyStrategy crossSourceAnomalyStrategy;
    private final RecommendationAggregator recommendationAggregator;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SignalEngineService(CleanQuoteRepository cleanQuoteRepository,
            SignalEntityRepository signalEntityRepository,
            RecommendationRepository recommendationRepository,
            TechnicalIndicatorStrategy technicalIndicatorStrategy,
            QuantScoringStrategy quantScoringStrategy,
            CrossSourceAnomalyStrategy crossSourceAnomalyStrategy,
            RecommendationAggregator recommendationAggregator) {
        this.cleanQuoteRepository = cleanQuoteRepository;
        this.signalEntityRepository = signalEntityRepository;
        this.recommendationRepository = recommendationRepository;
        this.technicalIndicatorStrategy = technicalIndicatorStrategy;
        this.quantScoringStrategy = quantScoringStrategy;
        this.crossSourceAnomalyStrategy = crossSourceAnomalyStrategy;
        this.recommendationAggregator = recommendationAggregator;
    }

    public List<Recommendation> runAll(List<String> symbols) {
        List<Recommendation> recommendations = new ArrayList<>();
        for (String symbol : symbols) {
            Recommendation recommendation = runOne(symbol);
            if (recommendation != null) {
                recommendations.add(recommendation);
            }
        }
        return recommendations;
    }

    private Recommendation runOne(String symbol) {
        List<CleanQuote> history = new ArrayList<>(cleanQuoteRepository.findTop50BySymbolAndSourceIsNotNullOrderByTsDesc(symbol));
        if (history.isEmpty()) {
            log.info("{} 沒有清洗後報價，略過訊號產生", symbol);
            return null;
        }
        Collections.reverse(history); // repository 回傳新到舊，策略要舊到新

        SignalResult technical = technicalIndicatorStrategy.evaluate(symbol, history);
        SignalResult quant = quantScoringStrategy.evaluate(symbol, history);
        SignalResult anomaly = crossSourceAnomalyStrategy.evaluate(symbol, history);

        Instant now = Instant.now();
        signalEntityRepository.saveAll(List.of(
                toEntity(symbol, technical, now),
                toEntity(symbol, quant, now),
                toEntity(symbol, anomaly, now)));

        AggregatedRecommendation aggregated = recommendationAggregator.aggregate(technical, quant, anomaly);
        String rationaleJson = toRationaleJson(aggregated);

        Recommendation recommendation = new Recommendation(symbol, aggregated.action(), aggregated.confidence(),
                rationaleJson, now);
        return recommendationRepository.save(recommendation);
    }

    private SignalEntity toEntity(String symbol, SignalResult result, Instant ts) {
        return new SignalEntity(symbol, result.strategyName(), result.signalType(), result.score(),
                result.rationale(), ts);
    }

    private String toRationaleJson(AggregatedRecommendation aggregated) {
        try {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("combinedScore", aggregated.combinedScore());
            List<Map<String, Object>> layers = new ArrayList<>();
            for (SignalResult signal : aggregated.signals()) {
                Map<String, Object> layer = new LinkedHashMap<>();
                layer.put("strategy", signal.strategyName());
                layer.put("signalType", signal.signalType());
                layer.put("score", signal.score());
                layer.put("rationale", signal.rationale());
                layers.add(layer);
            }
            map.put("layers", layers);
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            log.warn("序列化 rationale 失敗：{}", e.getMessage());
            return "{}";
        }
    }
}
