using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace VakaVPN;

public partial class OrbitDial : UserControl
{
    private bool working, connected, rendering, stopping;

    private TimeSpan? lastFrame;

    public OrbitDial()
    {
        InitializeComponent();
        IsVisibleChanged += (_, _) => SetRendering(IsVisible);
        Unloaded += (_, _) => SetRendering(false);
    }

    internal void Update(bool changing, bool on,bool disconnecting=false)
    {
        if (working == changing && connected == on && stopping==disconnecting) return;
        stopping=disconnecting;
        if (changing && !working) Rotation.Angle = 0;
        working = changing;
        connected = on;
        GrayMark.Visibility = on || changing ? Visibility.Hidden : Visibility.Visible;
        ColorMark.Visibility = on || changing ? Visibility.Visible : Visibility.Hidden;
        Comet.Opacity = changing ? 1 : 0;
        SetRendering(IsVisible);
    }

    private void SetRendering(bool enabled)
    {
        if (enabled && !SystemParameters.ClientAreaAnimation) {
            Halo.Opacity = connected ? 1 : working ? .17 : 0;
            LitRing.Opacity = connected ? 1 : 0;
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
        if (working) Rotation.Angle = (Rotation.Angle + (stopping?-1:1)*360d / 1.65 * dt) % 360;
        Halo.Opacity += ((connected ? 1 : working ? .17 : 0) - Halo.Opacity) * blend;
        LitRing.Opacity = working ? 0 : Halo.Opacity;
        if (!working && Math.Abs(Halo.Opacity-(connected?1:0)) < .004) {
            Halo.Opacity = connected ? 1 : 0;
            SetRendering(false);
        }
    }
}
