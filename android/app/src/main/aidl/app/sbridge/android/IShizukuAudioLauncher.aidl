package app.sbridge.android;

interface IShizukuAudioLauncher {
    void start(int port, in byte[] token) = 0;
    void grantSmsDeletion() = 1;
    void destroy() = 16777114;
}
