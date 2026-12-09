package tw.justin.stockwash.macro;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.MacroIndicatorRepository;
import tw.justin.stockwash.persistence.UsMacroIndicator;
import tw.justin.stockwash.persistence.UsMacroIndicatorRepository;

/**
 * 台灣/美股總經指標查詢與手動觸發端點。全市場共用一份，不綁定個股。
 */
@RestController
public class MacroController {

    private final MacroIngestionService macroIngestionService;
    private final MacroIndicatorRepository macroIndicatorRepository;
    private final UsMacroIngestionService usMacroIngestionService;
    private final UsMacroIndicatorRepository usMacroIndicatorRepository;

    public MacroController(MacroIngestionService macroIngestionService,
            MacroIndicatorRepository macroIndicatorRepository,
            UsMacroIngestionService usMacroIngestionService,
            UsMacroIndicatorRepository usMacroIndicatorRepository) {
        this.macroIngestionService = macroIngestionService;
        this.macroIndicatorRepository = macroIndicatorRepository;
        this.usMacroIngestionService = usMacroIngestionService;
        this.usMacroIndicatorRepository = usMacroIndicatorRepository;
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

    @GetMapping("/api/macro/us/run")
    public List<UsMacroIndicatorDto> runUs() {
        return usMacroIngestionService.ingestUsMacroIndicators();
    }

    @GetMapping("/api/macro/us/history")
    public List<UsMacroIndicatorDto> historyUs() {
        List<UsMacroIndicator> history = new ArrayList<>(usMacroIndicatorRepository.findTop24ByOrderByYearMonthDesc());
        Collections.reverse(history);
        return history.stream().map(UsMacroIndicatorDto::from).toList();
    }
}
