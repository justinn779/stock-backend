package tw.justin.stockwash.schedule;

/** 給其他套件的測試建立 KeepAliveService 並呼叫一次。 */
public final class KeepAliveServiceProbe {

    private KeepAliveServiceProbe() {
    }

    public static boolean ping(boolean enabled, String url) {
        KeepAliveService service = new KeepAliveService(enabled, url);
        try {
            return service.ping();
        } finally {
            if (!service.isActive()) {
                service.shutdown();
            }
        }
    }
}
