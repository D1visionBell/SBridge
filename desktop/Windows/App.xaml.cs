using System.Windows;

namespace SBridge;

public partial class App : Application
{
    private readonly Mutex single = new(false, @"Local\SBridgeReceiver-v1");
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        try { if (!single.WaitOne(0)) { Shutdown(); return; } }
        catch (AbandonedMutexException) { }
        new MainWindow().Show();
    }
}
