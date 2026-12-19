// TourBox presets live in Trek/TourBoxPresets/ (next to SynthDefLibrary/),
// one Function per file. This class sets the directory and lists them.
TourBoxPresets {
    *initClass {
        Class.initClassTree(TourBox);
        TourBox.presetDir = this.filenameSymbol.asString.dirname.dirname +/+ "TourBoxPresets";
    }

    // Post each preset with its file's first comment line; * marks the current one.
    *ls {
        var names = TourBox.presets;
        "TourBox presets (%):".format(TourBox.presetDir).postln;
        names.do { |name|
            var path = TourBox.presetPath(name), desc = "(registered)";
            (path.notNil and: { File.exists(path) }).if {
                desc = File.readAllString(path).split($\n)
                    .detect { |l| l.stripWhiteSpace.beginsWith("//") }
                    !? { |l| l.stripWhiteSpace.drop(2).stripWhiteSpace } ? ""
            };
            "  % %  %".format(
                (name == TourBox.currentPreset).if("*", " "),
                name.asString.padRight(12), desc).postln
        };
        ^names
    }
}
