package tw.justin.stockwash.macro;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.MacroIndicatorRepository;

/**
 * 台灣總經（景氣指標與燈號）查詢與手動觸發端點。全市場共用一份，不綁定個股。
 */
@RestController
public class MacroController {

    private final MacroIngestionService macroIngestionService;
    private final MacroIndicatorRepository macroIndicatorRepository;

    public MacroController(MacroIngestionService macroIngestionService,
            MacroIndicatorRepository macroIndicatorRepository) {
        this.macroIngestionService = macroIngestionService;
        this.macroIndicatorRepository = macroIndicatorRepository;
    }

    @GetMapping("/api/macro/run")
    public List<MacroIndicatorDto> run() {
        return macroIngestionService.ingestMacroIndicators();
    }

    @GetMapping("/api/macro/history")
    public List<MacroIndicatorDto> history() {
        List<MacroIndicator> history = new ArrayList<>(macroIndicatorRepository.findTop24ByOrderByYearMonthDesc());
        Collections.reverse(history);
        return history.stream().map(MacroIndicatorDto::from).toList();
    }
}
