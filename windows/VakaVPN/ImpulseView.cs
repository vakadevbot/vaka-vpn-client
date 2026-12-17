using System.Globalization;
using System.Windows;
using System.Windows.Media;
using System.Windows.Threading;

namespace VakaVPN;

public sealed class ImpulseView : FrameworkElement
{
    internal enum Stage { Off, Opening, Checking, Online, Error, Stopping }
    internal static readonly Brush Green = new SolidColorBrush(Color.FromRgb(112,235,194));
    internal static readonly Brush Red = new SolidColorBrush(Color.FromRgb(255,151,168));
    internal static readonly Brush Purple = new SolidColorBrush(Color.FromRgb(214,177,255));
    internal static readonly Brush Gray = new SolidColorBrush(Color.FromRgb(171,166,188));
    private readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromMilliseconds(33) };
    private Stage stage;
    private bool motion;
    private long started, connection;
    private string entry = "VPN";
    private string? exit;

    public ImpulseView()
    {
        timer.Tick += (_,_) => InvalidateVisual();
        IsVisibleChanged += (_,_) => Schedule();
        Unloaded += (_,_) => timer.Stop();
    }

    private void Schedule() => timer.IsEnabled = IsVisible && motion && (stage is Stage.Opening or Stage.Checking);

    internal void Update(long id, string[]? route, Stage next, bool animate)
    {
        string first = route is { Length: >0 } ? route[0] : "VPN";
        string? last = route is { Length: >1 } ? route[^1] : null;
        if (stage!=next || id!=connection || entry!=first || exit!=last)
            started = Environment.TickCount64;
        connection=id;
        stage=next;
        motion=animate && SystemParameters.ClientAreaAnimation;
        entry=first;
        exit=last;
        Schedule();
        InvalidateVisual();
    }

    protected override void OnRender(DrawingContext dc)
    {
        double w=Math.Max(265, ActualWidth);
        dc.PushTransform(new ScaleTransform(ActualWidth/w,ActualWidth/w));
        dc.PushTransform(new TranslateTransform(0,29));
        var elapsed=Environment.TickCount64-started;
        Brush color=stage switch {Stage.Online=>Green, Stage.Error=>Red,
            Stage.Opening or Stage.Checking=>Purple, _=>Gray};
        void Node(double x, string label, int type, Brush brush, double width)
        {
            var pen=new Pen(brush,1.7);
            dc.PushTransform(new TranslateTransform(x,0));
            dc.PushOpacity(.12);
            dc.DrawRoundedRectangle(brush,null,new Rect(-19,-19,38,38),11,11);
            dc.Pop();
            dc.DrawRoundedRectangle(null,pen,new Rect(-19,-19,38,38),11,11);
            if(type==0){
                dc.DrawRoundedRectangle(null,pen,new Rect(-12,-9,24,16),2,2);
                dc.DrawLine(pen,new Point(0,7),new Point(0,11));
                dc.DrawLine(pen,new Point(-6,11),new Point(6,11));
            } else if(type==1){
                foreach(int y in new[]{-9,1}){
                    dc.DrawRoundedRectangle(null,pen,new Rect(-11,y,22,7),2,2);
                    dc.DrawEllipse(brush,null,new Point(-7,y+3.5),1.2,1.2);
                }
            } else {
                dc.DrawEllipse(null,pen,new Point(),11,11);
                dc.DrawEllipse(null,pen,new Point(),5,11);
                dc.DrawLine(pen,new Point(-11,0),new Point(11,0));
            }
            var name=new FormattedText(label,CultureInfo.CurrentUICulture,FlowDirection.LeftToRight,
                new Typeface("Segoe UI Semibold"),12,brush,VisualTreeHelper.GetDpi(this).PixelsPerDip){
                MaxTextWidth=width, MaxLineCount=1, Trimming=TextTrimming.CharacterEllipsis, TextAlignment=TextAlignment.Center};
            dc.DrawText(name,new Point(-width/2,24));
            dc.Pop();
        }
        void Arrow(double a,double b,Brush brush,bool head=true)
        {
            bool waiting=brush==Purple;
            double p=motion && waiting ? Math.Min(1,elapsed/210d):1;
            double x=a+(b-a)*p*(2-p);
            var pen=new Pen(brush,2.4){StartLineCap=PenLineCap.Round,EndLineCap=PenLineCap.Round};
            if(brush==Gray)pen.DashStyle=DashStyles.Dot;
            dc.DrawLine(pen,new Point(a,0),new Point(x,0));
            if(!head || brush==Gray)return;
            foreach(int sign in new[]{-1,1})
                dc.DrawLine(pen,new Point(x-5*p,4*sign*p),new Point(x,0));
            double mid=(a+b)/2;
            if(waiting && p==1){
                for(int j=-1;j<=1;j++){
                    dc.PushOpacity(motion ? .62+.37*Math.Cos(elapsed*.011-j*1.1):1);
                    dc.DrawEllipse(brush,null,new Point(mid+j*8,12),2.5,2.5);
                    dc.Pop();
                }
            }
            if(brush==Red){
                dc.DrawEllipse(Red,null,new Point(mid,0),8,8);
                foreach(int sign in new[]{-1,1})
                    dc.DrawLine(new Pen(Brushes.Black,1.8),new Point(mid-3,3*sign),new Point(mid+3,-3*sign));
            }
        }
        bool multi=exit!=null;
        double a=multi?w*.12:w*.22,b=multi?w*.41:w*.78,d=w*.88,h=(b+d)/2;
        Brush first=multi && stage==Stage.Checking ? Gray : color;
        Node(a,"Мой ПК",0,color==Gray?Gray:Purple,w*.23);
        Arrow(a+21,b-21,first);
        Node(b,entry,1,first,w*.29);
        if(exit!=null){
            Brush last=stage==Stage.Opening?Gray:color;
            Arrow(b+21,h-16,last,false);
            for(int i=-1;i<=1;i++)dc.DrawEllipse(Gray,null,new Point(h+i*8,0),2.4,2.4);
            Arrow(h+16,d-21,last);
            Node(d,exit,2,last,w*.23);
        }
        dc.Pop();
        dc.Pop();
    }
}
