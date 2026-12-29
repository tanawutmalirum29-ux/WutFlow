# AI 1.6.5: first-page seed picker review

90 reviewed vectors (18 per species), made from the user-confirmed wheat, corn, soybean, sugarcane and carrot picker icons in two distinct backgrounds. Includes tight/shifted icon crops, actual icon-and-count crops, and neutralized count glyph variants, so the quantity printed on a badge is not the label. No screenshot or image crop is packaged.

These five `review.seed_*` labels are category `picker`, kind `MENU`. Keep them in the explicit picker review index, not the farm landmark or global action-authorizing index. They are read-only suggestions. A gesture still requires the existing positive UI/geometry, exact seed type, and two fresh verified frames.

Cross-frame holdout with the previous 809 reviewed vectors: all ten icon-only samples top-1 correct, cosine 0.919–0.966 with runner-up margin 0.132–0.192. All 20 icon-and-badge context samples top-1 correct; 13 pass both score >=0.85 and margin >=0.07, seven are uncertain and must abstain. Context alone must never override icon evidence. All 14 negative real crops (wheat field, soil, road, grass, arrow only, badge only, unrelated machine/chicken) score below 0.85 for every seed class (maximum 0.822). Two screenshots, not broad device/zoom validation.

Reviewed vectors merge to 899 total, 34 classes. The permanent field layout is byte-equivalent in data with only its version advanced to 1.6.5.
