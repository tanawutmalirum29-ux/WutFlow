# AI inventory review: ยุ้งฉาง

42 reviewed vectors (7 per class) for the six confirmed or already-catalogued crop appearances in the user's cream-panel inventory screenshot: wheat, corn, soybean, sugarcane, carrot, tomato. Quantity text was removed from every crop before embedding; no raw screenshot, image crop or quantities are packaged.

Labels are `review.inventory_*`, category `inventory`, kind `MENU`. Treat this data only as explicit inventory-modal review, separate from picker, farm landmark and gesture-authorizing knowledge.

Held-out native-resolution crop variations from the same single screenshot: 18/18 correctly pass cosine >= .85 and margin >= .07 against all existing 899 reviewed vectors plus the new inventory classes. Minimum score .864; minimum margin .092. This is a crop-variation test, not a new independent gameplay frame.

20 negative crops from actual screenshots (blank panel, quantity-only, unconfirmed inventory items, picker icons, field, road, dirt): no inventory class is the overall top result above .85. Two known picker icons have inventory-only cosine .857/.851; require actual inventory modal context and compare against the picker index or full read-only review. Do not infer inventory context from a single flower or crop image.

Together with the picker candidate, the reviewed vector count becomes 941 / 40 classes. No permanent farm layout or action vectors changed by this pack.
