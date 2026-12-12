using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Runtime.InteropServices;
using System.Windows.Forms;

internal static class EasyDdlAppearance
{
    private static readonly bool Dark = Environment.GetEnvironmentVariable("EASYDDL_APPEARANCE") == "dark";
    internal static readonly Color Surface = Gray(Dark ? 0x1c : 0xff);
    private static readonly Color Fill = Gray(Dark ? 0x24 : 0xf7);
    private static readonly Color Ink = Gray(Dark ? 0xf2 : 0x18);
    private static readonly Color Muted = Gray(Dark ? 0xb3 : 0x56);
    private static readonly Color Border = Gray(Dark ? 0x3d : 0xde);
    private static readonly Color Hover = Gray(Dark ? 0x2b : 0xed);
    private static readonly Color Pressed = Gray(Dark ? 0x33 : 0xea);
    private static readonly Color FocusInk = Dark ? Color.FromArgb(0xaa, 0xc4, 0xff) : Color.FromArgb(0x1e, 0x4f, 0xd3);
    private const int ImmersiveMode = 20, CaptionColor = 35, CaptionText = 36;

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr window, int attribute, ref int value, int size);

    private static Color Gray(int shade) { return Color.FromArgb(shade, shade, shade); }

    internal static void Apply(Form window)
    {
        window.BackColor = Surface;
        window.ForeColor = Ink;
        Style(window.Controls);
        window.HandleCreated += delegate { StyleCaption(window); };
        if (window.IsHandleCreated) StyleCaption(window);
    }

    private static void StyleCaption(Form window)
    {
        if (!Dark || SystemInformation.HighContrast || window.FormBorderStyle == FormBorderStyle.None) return;
        int immersive = 1;
        int background = ColorTranslator.ToWin32(Surface);
        int foreground = ColorTranslator.ToWin32(Ink);
        DwmSetWindowAttribute(window.Handle, ImmersiveMode, ref immersive, sizeof(int));
        DwmSetWindowAttribute(window.Handle, CaptionColor, ref background, sizeof(int));
        DwmSetWindowAttribute(window.Handle, CaptionText, ref foreground, sizeof(int));
    }

    internal static Button ToolbarButton(string title) { return new RoundedButton { Text = title }; }

    private static void Style(Control.ControlCollection controls)
    {
        foreach (Control control in controls)
        {
            if (control is Panel)
            {
                control.BackColor = Surface;
                Style(control.Controls);
            }
            else if (control is TextBoxBase || control is Label || control is CheckBox)
            {
                control.BackColor = Surface;
                control.ForeColor = Ink;
            }
        }
    }

    private sealed class RoundedButton : Button
    {
        internal RoundedButton()
        {
            AutoSize = true;
            FlatStyle = FlatStyle.Flat;
            UseVisualStyleBackColor = false;
            Cursor = Cursors.Hand;
            Padding = new Padding(9, 4, 9, 4);
            MinimumSize = new Size(34, 32);
            SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var graphics = e.Graphics;
            graphics.Clear(Surface);
            graphics.SmoothingMode = SmoothingMode.AntiAlias;
            var box = new Rectangle(1, 1, ClientSize.Width - 3, ClientSize.Height - 3);
            if (box.Width <= 0 || box.Height <= 0) return;
            bool hovered = Enabled && ClientRectangle.Contains(PointToClient(MousePosition));
            bool pressed = hovered && (MouseButtons & MouseButtons.Left) != 0;
            int diameter = Math.Min(Math.Min(box.Width, box.Height), (int)Math.Round(20 * graphics.DpiX / 96));
            using (var path = new GraphicsPath())
            using (var fill = new SolidBrush(!Enabled ? Surface : pressed ? Pressed : hovered ? Hover : Fill))
            using (var edge = new Pen(Focused && ShowFocusCues ? FocusInk : Border))
            {
                path.AddArc(box.Left, box.Top, diameter, diameter, 180, 90);
                path.AddArc(box.Right - diameter, box.Top, diameter, diameter, 270, 90);
                path.AddArc(box.Right - diameter, box.Bottom - diameter, diameter, diameter, 0, 90);
                path.AddArc(box.Left, box.Bottom - diameter, diameter, diameter, 90, 90);
                path.CloseFigure();
                graphics.FillPath(fill, path);
                graphics.DrawPath(edge, path);
            }
            TextRenderer.DrawText(graphics, Text, Font, box, Enabled ? Ink : Muted,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.EndEllipsis);
        }
    }
}
