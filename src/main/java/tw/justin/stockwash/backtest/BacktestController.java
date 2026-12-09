package tw.justin.stockwash.backtest;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BacktestController {

    private final BacktestService backtestService;

    public BacktestController(BacktestService backtestService) {
        this.backtestService = backtestService;
    }

    @GetMapping("/api/backtest/{code}")
    public BacktestResultDto run(@PathVariable String code) {
        return backtestService.run(code);
    }
}
