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
        working = changing;
        connected = on;
        SetRendering(IsVisible);
    }

    private void SetRendering(bool enabled)
    {
        if (enabled && !SystemParameters.ClientAreaAnimation) {
            Halo.Opacity = connected ? 1 : 0;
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
        double blend = 1 - Math.Exp(-dt / .42);
        velocity += ((working ? 48 : connected ? 12.5 : 0) - velocity) * blend;
        Rotation.Angle = (Rotation.Angle + velocity * dt) % 360;
        Halo.Opacity += ((connected ? 1 : 0) - Halo.Opacity) * blend;
        if (!working && !connected && velocity < .1 && Halo.Opacity < .004) {
            Halo.Opacity = 0;
            SetRendering(false);
        }
    }
}
