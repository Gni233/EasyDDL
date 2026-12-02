using System;
using System.Drawing;
using System.Windows.Forms;

internal static class EasyDdlAppearance
{
    private static readonly bool Dark = Environment.GetEnvironmentVariable("EASYDDL_APPEARANCE") == "dark";
    private static readonly Color Surface = Dark ? Color.FromArgb(0x1a, 0x22, 0x30) : Color.White;
    private static readonly Color Fill = Dark ? Color.FromArgb(0x28, 0x34, 0x48) : Color.FromArgb(0xf5, 0xf7, 0xfa);
    private static readonly Color Ink = Dark ? Color.FromArgb(0xf1, 0xf4, 0xfa) : Color.FromArgb(0x17, 0x20, 0x33);
    private static readonly Color Border = Dark ? Color.FromArgb(0x3e, 0x4b, 0x61) : Color.FromArgb(0xd3, 0xdb, 0xe7);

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
            }
            else if (control is TextBoxBase || control is Label || control is CheckBox)
            {
                control.BackColor = Surface;
                control.ForeColor = Ink;
            }
        }
    }
}
