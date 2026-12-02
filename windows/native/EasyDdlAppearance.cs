using System;
using System.Drawing;
using System.Windows.Forms;

internal static class EasyDdlAppearance
{
    private static readonly bool Dark = Environment.GetEnvironmentVariable("EASYDDL_APPEARANCE") == "dark";
    internal static readonly Color Surface = Gray(Dark ? 0x1c : 0xff);
    private static readonly Color Fill = Gray(Dark ? 0x2b : 0xf7);
    private static readonly Color Ink = Gray(Dark ? 0xf2 : 0x18);
    private static readonly Color Border = Gray(Dark ? 0x42 : 0xd9);
    private static readonly Color Hover = Gray(Dark ? 0x37 : 0xe8);
    private static readonly Color Pressed = Gray(Dark ? 0x42 : 0xd9);

    private static Color Gray(int shade) { return Color.FromArgb(shade, shade, shade); }

    internal static void Apply(Form window)
    {
        window.BackColor = Surface;
        window.ForeColor = Ink;
        Style(window.Controls);
    }

    private static void Style(Control.ControlCollection controls)
    {
        foreach (Control control in controls)
        {
            if (control is Panel)
            {
                control.BackColor = Surface;
                Style(control.Controls);
            }
            else if (control is Button)
            {
                var button = (Button)control;
                button.UseVisualStyleBackColor = false;
                button.FlatStyle = FlatStyle.Flat;
                button.BackColor = Fill;
                button.ForeColor = Ink;
                button.FlatAppearance.BorderColor = Border;
                button.FlatAppearance.MouseOverBackColor = Hover;
                button.FlatAppearance.MouseDownBackColor = Pressed;
            }
            else if (control is TextBoxBase || control is Label || control is CheckBox)
            {
                control.BackColor = Surface;
                control.ForeColor = Ink;
            }
        }
    }
}
