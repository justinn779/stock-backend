package tw.justin.stockwash.api;

import tw.justin.stockwash.persistence.TrackedSymbol;

public record TrackedSymbolDto(String code, String market, String nameZh, String nameEn) {

    public static TrackedSymbolDto from(TrackedSymbol symbol) {
        return new TrackedSymbolDto(symbol.getCode(), symbol.getMarket(), symbol.getNameZh(), symbol.getNameEn());
    }
}
