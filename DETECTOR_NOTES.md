# Detector update — winter Telegram mini-app skin

## Visual cues used
- Bird candidate: co-occurring Santa-hat red, blue body, and orange beak pixels in the left 36% of the playfield. Blue pixels alone are not sufficient.
- Pipe candidate: bright saturated cyan/blue pixels forming two long vertical runs in the same column, with a plausible vertical gap between them.
- A candidate is rejected unless both the bird and a paired pipe gap are found in the same frame.
- If a frame is rejected, the autopilot is switched OFF (fail-closed); it does not keep issuing taps while blind.

## Supplied recording review
The supplied 20.46 s recording was sampled visually. At about 2 s the bird is visible before a pipe enters; around 3 s the bird and a paired cyan pipe are both visible. Later frames include a result screen, which should not qualify because it has no paired pipe gap. This is a visual review, not a measured detector-accuracy test.

## Limitations
This is a hand-tuned pixel heuristic, not a trained object detector. It can miss objects under animation, scaling, overlays, or different game states, and may confuse decorative pixels. It has not been run on the Samsung Galaxy A17 4G. Autopilot remains OFF by default and should only be tested in a disposable session after confirming stable recognition. No claim of successful autonomous play is made.
