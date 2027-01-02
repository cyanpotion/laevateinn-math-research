package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.RealtimeAccount;

/** The desktop dialog and its fixture drive the same session controls. */
interface RealtimeClient extends AutoCloseable {
    void refreshDevices();
    void selectInput(int index);
    void selectOutput(int index);
    void start(RealtimeAccount account);
    void pause();
    void resume();
    void reconnect(RealtimeAccount account);
    void stop();
    @Override void close();
    StudioRealtime.View view();
    long revision();
}
