package com.dennis.masterroom.ui;

import com.dennis.masterroom.engine.GenreBlend;
import com.dennis.masterroom.engine.Target;
import java.util.Arrays;

import static com.dennis.masterroom.engine.Target.Style.*;

/**
 * UI-only names for existing manually selectable starting blends.
 * These are editorial suggestions, not independently measured historical curves.
 * No additional DSP, target strength, protection policy or persistent format.
 */
public enum GenreShortcuts {
    NEW_WAVE("1980s New Wave", new Target.Style[]{EIGHTIES_POP, SYNTH_POP, ALT_ROCK}, new double[]{.40, .35, .25}),
    SYNTH_ROCK("Atmospheric Synth Rock", new Target.Style[]{SYNTH_POP, ALT_ROCK, AMBIENT}, new double[]{.60, .25, .15}),
    POST_GRUNGE("Late-1990s Post-Grunge", new Target.Style[]{GRUNGE, ALT_ROCK, SOFT_ROCK}, new double[]{.50, .35, .15}),
    ARENA_ROCK("1980s Arena Rock", new Target.Style[]{POWER_BALLAD, HARD_ROCK, CLASSIC_ROCK}, new double[]{.50, .35, .15}),
    NASHVILLE_POP("1990s Nashville Country-Pop", new Target.Style[]{COUNTRY, COUNTRY_ROCK, POP_ROCK}, new double[]{.60, .25, .15}),
    AUSTRALIAN_COUNTRY("1970s Australian Country", new Target.Style[]{BUSH_COUNTRY, CLASSIC_COUNTRY, FOLK}, new double[]{.55, .35, .10});

    public final String label;
    private final Target.Style[] styles;
    private final double[] weights;

    GenreShortcuts(String label, Target.Style[] styles, double[] weights) {
        this.label = label;
        this.styles = styles.clone();
        this.weights = weights.clone();
    }

    /** A fresh normal blend, with no persistent shared mutable state. */
    public GenreBlend blend() {
        return new GenreBlend(Arrays.asList(styles.clone()), weights.clone());
    }

    public String menuLabel() { return label + "\n" + blend().label(); }

    /** Match by full ordered components and weights, never by displayed integer percentages. */
    public static GenreShortcuts matching(GenreBlend selected) {
        if (selected == null) return null;
        for (GenreShortcuts shortcut : values()) {
            GenreBlend recipe = shortcut.blend();
            if (!recipe.styles().equals(selected.styles())) continue;
            boolean same = true;
            for (int i = 0; i < recipe.size(); i++)
                same &= Math.abs(recipe.weight(i) - selected.weight(i)) <= 1e-12;
            if (same) return shortcut;
        }
        return null;
    }

    public static String selectionLabel(GenreBlend selected) {
        GenreShortcuts shortcut = matching(selected);
        return shortcut == null ? selected.label() : shortcut.label;
    }
}
