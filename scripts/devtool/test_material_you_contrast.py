from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / 'app/src/main/java/com/sdvsync'

class MaterialYouContrast(unittest.TestCase):
    def test_root_match_and_platform_fallback(self):
        theme = (MAIN/'ui/theme/Theme.kt').read_text()
        palette = (MAIN/'ui/theme/CinderboxMaterialColors.kt').read_text()
        self.assertIn('LocalContentColor provides scheme.onBackground', theme)
        self.assertIn('LocalCinderboxPalette provides palette', theme)
        self.assertIn('Build.VERSION.SDK_INT >= Build.VERSION_CODES.S', palette)
        self.assertIn('dynamicDarkColorScheme(context)', palette)
        self.assertIn('else fallback', palette)
        for role in ('Primary', 'PrimaryContainer', 'Secondary', 'Tertiary', 'Error'):
            self.assertIn(f'on{role} = readableColor(on{role}', palette)
        self.assertIn('worst(preferred) >= 4.5f', palette)

    def test_compose_value_class_is_not_used_as_vararg(self):
        palette = (MAIN/'ui/theme/CinderboxMaterialColors.kt').read_text()
        self.assertIn('backgrounds: List<Color>', palette)
        self.assertIn('readableColor(preferred, listOf(background))', palette)
        self.assertNotRegex(palette, r'vararg\s+\w+\s*:\s*Color')
        self.assertNotIn(', *surfaces)', palette)
        self.assertNotIn(', *backgrounds)', palette)

    def test_custom_screens_do_not_bypass_active_palette(self):
        for source in (MAIN/'ui').rglob('*.kt'):
            self.assertNotIn('import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark', source.read_text(), str(source))
        home = (MAIN/'ui/screens/HomeScreen.kt').read_text()
        self.assertIn('containerColor = Dark.Mint, contentColor = Dark.OnMint', home)
        self.assertIn('color = palette.OnMint', home)
        self.assertIn('containerColor = scheme.tertiary, contentColor = scheme.onTertiary', home)
        nav = (MAIN/'ui/components/StardewBottomBar.kt').read_text()
        self.assertIn('if (selected) Dark.OnMint else Dark.Muted', nav)
        overlay = (MAIN/'console/ConsoleOverlayView.kt').read_text()
        self.assertIn('CinderboxPalette(cinderboxColorScheme(context))', overlay)
        self.assertIn('setTextColor(palette.OnMint.toArgb())', overlay)

if __name__ == '__main__': unittest.main()
