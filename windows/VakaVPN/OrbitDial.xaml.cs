using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace VakaVPN;

public partial class OrbitDial : UserControl
{
    private bool working, connected, rendering;
    private double velocity;
    private TimeSpan? lastFrame;

    public OrbitDial()
    {
        InitializeComponent();
        IsVisibleChanged += (_, _) => SetRendering(IsVisible);
        Unloaded += (_, _) => SetRendering(false);
    }

    internal void Update(bool changing, bool on)
    {
        if (working == changing && connected == on) return;
        if (changing && !working) velocity = 180;
        working = changing;
        connected = on;
        DiskTop.Color = on ? Color.FromRgb(112,71,148) : changing ? Color.FromRgb(89,67,109) : Color.FromRgb(60,59,69);
        DiskBase.Color = on ? Color.FromRgb(56,33,70) : changing ? Color.FromRgb(43,32,52) : Color.FromRgb(32,31,41);
        Disk.Stroke = new SolidColorBrush(on ? Color.FromRgb(174,101,255) : changing ? Color.FromRgb(175,131,254) : Color.FromRgb(119,116,129));
        Comet.Opacity = changing ? 1 : 0;
        SetRendering(IsVisible);
    }

    private void SetRendering(bool enabled)
    {
        if (enabled && !SystemParameters.ClientAreaAnimation) {
            Halo.Opacity = connected ? 1 : working ? .42 : 0;
            velocity = 0;
            enabled = false;
        }
        if (enabled == rendering) return;
        rendering = enabled;
        lastFrame = null;
        if (enabled) CompositionTarget.Rendering += Frame;
        else CompositionTarget.Rendering -= Frame;
    }

    private void Frame(object? sender, EventArgs e)
    {
        var now = ((RenderingEventArgs)e).RenderingTime;
        double dt = Math.Clamp((now - (lastFrame ?? now)).TotalSeconds, 0, .05);
        lastFrame = now;
        double blend = 1 - Math.Exp(-dt / .13);
        velocity += ((working ? 160 : 0) - velocity) * blend;
        Rotation.Angle = (Rotation.Angle + velocity * dt) % 360;
        Halo.Opacity += ((connected ? 1 : working ? .42 : 0) - Halo.Opacity) * blend;
        if (!working && velocity < .1 && Math.Abs(Halo.Opacity-(connected?1:0)) < .004) {
            Halo.Opacity = connected ? 1 : 0;
            SetRendering(false);
        }
    }
}
