package kr.screenmatch.lab;

import java.util.concurrent.CopyOnWriteArrayList;

final class BackgroundState {
    static volatile boolean running;
    static volatile String message = "중지됨 · Chrome·삼성 인터넷을 5초 간격으로 검사";
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    static void set(boolean enabled, String text) {
        if (running == enabled && message.equals(text)) return;
        running = enabled; message = text;
        for (Runnable listener : listeners) listener.run();
    }
    static void addListener(Runnable listener) { listeners.add(listener); }
    static void removeListener(Runnable listener) { listeners.remove(listener); }
    private BackgroundState() {}
}
