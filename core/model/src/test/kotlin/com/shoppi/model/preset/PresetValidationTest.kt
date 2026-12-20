
package com.shoppi.model.preset

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Quantity
import org.junit.Test

private fun textField(key: String = "remarks", label: String = "Remarks") =
    PresetFieldDef(key = key, label = label, type = PresetFieldType.TEXT)

private fun numberField(key: String = "capacity_ton", label: String = "Capacity", unit: String? = "ton") =
    PresetFieldDef(key = key, label = label, type = PresetFieldType.NUMBER, unit = unit)

private fun selectField(key: String = "type", label: String = "Type") =
    PresetFieldDef(
        key = key,
        label = label,
        type = PresetFieldType.SELECT,
        options = listOf("Split", "Window"),
    )

private fun boolField(key: String = "warranty", label: String = "Warranty") =
    PresetFieldDef(key = key, label = label, type = PresetFieldType.BOOLEAN)

private fun acPreset(
    hasModelNo: Boolean = true,
    modelNoRequired: Boolean = true,
    fields: List<PresetFieldDef> = listOf(numberField(), selectField(), numberField("wattage", "Wattage", "W")),
    keyFields: List<String> = listOf("capacity_ton"),
) = PresetDefinition(
    key = "air_conditioner",
    label = "Air Conditioner",
    displayNoun = "AC",
    shopType = "electronics",
    group = "home_appliances",
    categorySlug = "air-conditioners",
    aliases = listOf("ac", "split ac"),
    keywords = listOf("ton", "inverter ac"),
    fields = fields,
    hasBrand = true,
    hasModelNo = hasModelNo,
    modelNoRequired = modelNoRequired,
    defaultHsn = "8415",
    defaultGstPercent = 18,
    defaultUnit = "Nos",
    defaultIsStockTracked = true,
    keyFields = keyFields,
)

private fun validDraft(
    preset: PresetDefinition? = acPreset(),
    name: String? = "Daikin AC",
    brand: String? = "Daikin",
    modelNo: String? = "ATFX35",
    modelNoNotApplicable: Boolean = false,
    attributes: Map<String, PresetAttributeValue> = mapOf(
        "capacity_ton" to PresetAttributeValue.Number(Quantity(1500)),
        "type" to PresetAttributeValue.Text("Split"),
    ),
) = PresetValidation.validateItemDraft(
    preset = preset,
    name = name,
    brand = brand,
    modelNo = modelNo,
    modelNoNotApplicable = modelNoNotApplicable,
    attributes = attributes,
)

class PresetValidationTest {

    @Test fun `blank name is required`() {
        val result = validDraft(name = "  ")

        assertThat(result.isValid).isFalse()
        assertThat(result.errors["name"]).isEqualTo("Name is required")
    }

    @Test fun `name and brand are trimmed in normalized result`() {
        val result = validDraft(name = "  Daikin AC  ", brand = "  Daikin  ")

        assertThat(result.name).isEqualTo("Daikin AC")
        assertThat(result.brand).isEqualTo("Daikin")
        assertThat(result.isValid).isTrue()
    }

    @Test fun `model is required when preset requires it and not waived`() {
        val result = validDraft(modelNo = " ")

        assertThat(result.errors["modelNo"]).isEqualTo("Model number is required")
        assertThat(result.modelNo).isNull()
    }

    @Test fun `model not applicable waives required model and forces model null`() {
        val result = validDraft(modelNo = "ATFX35", modelNoNotApplicable = true)

        assertThat(result.isValid).isTrue()
        assertThat(result.modelNo).isNull()
        assertThat(result.modelNoNotApplicable).isTrue()
    }

    @Test fun `model optional preset allows blank model`() {
        val result = validDraft(preset = acPreset(modelNoRequired = false), modelNo = "")

        assertThat(result.isValid).isTrue()
        assertThat(result.modelNo).isNull()
    }

    @Test fun `no-model preset forces model null and not applicable even when model supplied`() {
        val preset = acPreset(hasModelNo = false, modelNoRequired = false)
        val result = validDraft(preset = preset, name = "Gas Filling XYZ", modelNo = "XYZ")

        assertThat(result.isValid).isTrue()
        assertThat(result.modelNo).isNull()
        assertThat(result.modelNoNotApplicable).isTrue()
    }

    @Test fun `clean name rule rejects name containing model as whole token`() {
        val result = validDraft(name = "Daikin AC ATFX35", modelNo = "ATFX35")

        assertThat(result.errors["name"]).isEqualTo("Name must not contain the model number")
    }

    @Test fun `clean name rule is case insensitive and punctuation bounded`() {
        val result = validDraft(name = "Unit (atfx35).", modelNo = "ATFX35")

        assertThat(result.errors["name"]).isEqualTo("Name must not contain the model number")
    }

    @Test fun `clean name rule allows model as substring of a longer token`() {
        val result = validDraft(name = "ATFX350 blower", modelNo = "ATFX35")

        assertThat(result.errors).isEmpty()
    }

    @Test fun `clean name rule does not apply without a preset`() {
        val result = validDraft(preset = null, name = "Legacy ATFX35", modelNo = "ATFX35")

        assertThat(result.errors).isEmpty()
    }

    @Test fun `text attribute over 120 trimmed chars errors with web message`() {
        val preset = acPreset(fields = listOf(textField()), keyFields = emptyList())
        val result = validDraft(
            preset = preset,
            attributes = mapOf("remarks" to PresetAttributeValue.Text("a".repeat(121))),
        )

        assertThat(result.errors["attributes.remarks"])
            .isEqualTo("Remarks must be 120 characters or fewer")
    }

    @Test fun `text attribute at 120 chars is accepted and stored trimmed`() {
        val preset = acPreset(fields = listOf(textField()), keyFields = emptyList())
        val padded = "  " + "a".repeat(120) + "  "
        val result = validDraft(
            preset = preset,
            attributes = mapOf("remarks" to PresetAttributeValue.Text(padded)),
        )

        assertThat(result.isValid).isTrue()
        assertThat(result.attributes["remarks"])
            .isEqualTo(PresetAttributeValue.Text("a".repeat(120)))
    }

    @Test fun `blank text attribute is omitted without error`() {
        val preset = acPreset(fields = listOf(textField()), keyFields = emptyList())
        val result = validDraft(
            preset = preset,
            attributes = mapOf("remarks" to PresetAttributeValue.Text("   ")),
        )

        assertThat(result.isValid).isTrue()
        assertThat(result.attributes).isEmpty()
    }

    @Test fun `negative number attribute errors with web message`() {
        val result = validDraft(
            attributes = mapOf("capacity_ton" to PresetAttributeValue.Number(Quantity(-1000))),
        )

        assertThat(result.errors["attributes.capacity_ton"]).isEqualTo("Enter a valid Capacity")
    }

    @Test fun `zero number attribute is present not omitted`() {
        val result = validDraft(
            attributes = mapOf("capacity_ton" to PresetAttributeValue.Number(Quantity(0))),
        )

        assertThat(result.isValid).isTrue()
        assertThat(result.attributes["capacity_ton"])
            .isEqualTo(PresetAttributeValue.Number(Quantity(0)))
    }

    @Test fun `raw number strings parse to milli and blank is absent`() {
        val ok = PresetValidation.normalizeRawField(numberField(), "2.5")
        assertThat(ok.error).isNull()
        assertThat(ok.value).isEqualTo(PresetAttributeValue.Number(Quantity(2500)))

        val negative = PresetValidation.normalizeRawField(numberField(), "-1")
        assertThat(negative.error).isEqualTo("Enter a valid Capacity")

        val notANumber = PresetValidation.normalizeRawField(numberField(), "abc")
        assertThat(notANumber.error).isEqualTo("Enter a valid Capacity")

        val blank = PresetValidation.normalizeRawField(numberField(), "  ")
        assertThat(blank.value).isNull()
        assertThat(blank.error).isNull()
    }

    @Test fun `select outside options errors and membership is case sensitive`() {
        val lower = validDraft(
            attributes = mapOf("type" to PresetAttributeValue.Text("split")),
        )
        assertThat(lower.errors["attributes.type"]).isEqualTo("Choose a valid Type")

        val padded = validDraft(
            attributes = mapOf("type" to PresetAttributeValue.Text("  Split  ")),
        )
        assertThat(padded.isValid).isTrue()
        assertThat(padded.attributes["type"]).isEqualTo(PresetAttributeValue.Text("Split"))
    }

    @Test fun `boolean typed values are accepted including false present`() {
        val preset = acPreset(fields = listOf(boolField()), keyFields = emptyList())
        val result = validDraft(
            preset = preset,
            attributes = mapOf("warranty" to PresetAttributeValue.Bool(false)),
        )

        assertThat(result.isValid).isTrue()
        assertThat(result.attributes["warranty"])
            .isEqualTo(PresetAttributeValue.Bool(false))
    }

    @Test fun `boolean raw accepts true false yes no 1 0 case insensitively`() {
        val field = boolField()
        assertThat(PresetValidation.normalizeRawField(field, "yes").value)
            .isEqualTo(PresetAttributeValue.Bool(true))
        assertThat(PresetValidation.normalizeRawField(field, "True").value)
            .isEqualTo(PresetAttributeValue.Bool(true))
        assertThat(PresetValidation.normalizeRawField(field, "1").value)
            .isEqualTo(PresetAttributeValue.Bool(true))
        assertThat(PresetValidation.normalizeRawField(field, "NO").value)
            .isEqualTo(PresetAttributeValue.Bool(false))
        assertThat(PresetValidation.normalizeRawField(field, "false").value)
            .isEqualTo(PresetAttributeValue.Bool(false))
        assertThat(PresetValidation.normalizeRawField(field, "0").value)
            .isEqualTo(PresetAttributeValue.Bool(false))
        assertThat(PresetValidation.normalizeRawField(field, "maybe").error)
            .isEqualTo("Choose a valid Warranty")
        assertThat(PresetValidation.normalizeRawField(field, "").value).isNull()
        assertThat(PresetValidation.normalizeRawField(field, "").error).isNull()
    }

    @Test fun `undeclared attributes are dropped from normalized result`() {
        val result = validDraft(
            attributes = mapOf(
                "capacity_ton" to PresetAttributeValue.Number(Quantity(1500)),
                "bogus" to PresetAttributeValue.Text("leak"),
            ),
        )

        assertThat(result.isValid).isTrue()
        assertThat(result.attributes.keys).containsExactly("capacity_ton")
    }

    @Test fun `complete valid draft passes with empty errors`() {
        val result = validDraft()

        assertThat(result.isValid).isTrue()
        assertThat(result.errors).isEmpty()
    }
}

class CustomPresetValidationTest {

    private fun validInput(
        label: String? = "My Preset",
        categoryId: String? = "cat-1",
        fields: List<CustomPresetFieldDraft> = listOf(
            CustomPresetFieldDraft(key = "power", label = "Power", type = PresetFieldType.TEXT),
        ),
        defaultHsn: String? = null,
        defaultGstPercent: Int? = 18,
        defaultUnit: String? = "Nos",
    ) = CustomPresetDraftInput(
        label = label,
        categoryId = categoryId,
        fields = fields,
        defaultHsn = defaultHsn,
        defaultGstPercent = defaultGstPercent,
        defaultUnit = defaultUnit,
        defaultIsStockTracked = true,
        hasModelNo = true,
    )

    @Test fun `valid custom preset input has no errors and blank hsn is allowed`() {
        assertThat(PresetValidation.validateCustomPresetInput(validInput())).isEmpty()
        assertThat(PresetValidation.validateCustomPresetInput(validInput(defaultHsn = ""))).isEmpty()
    }

    @Test fun `label required and max length messages`() {
        assertThat(PresetValidation.validateCustomPresetInput(validInput(label = "  ")))
            .containsExactly("Label is required")
        assertThat(PresetValidation.validateCustomPresetInput(validInput(label = "x".repeat(61))))
            .containsExactly("Label must be 60 characters or fewer")
        assertThat(PresetValidation.validateCustomPresetInput(validInput(label = "x".repeat(60))))
            .isEmpty()
    }

    @Test fun `category gst and unit messages`() {
        assertThat(PresetValidation.validateCustomPresetInput(validInput(categoryId = "")))
            .containsExactly("Category is required")
        assertThat(PresetValidation.validateCustomPresetInput(validInput(defaultGstPercent = null)))
            .containsExactly("GST must be between 0 and 28")
        assertThat(PresetValidation.validateCustomPresetInput(validInput(defaultGstPercent = 29)))
            .containsExactly("GST must be between 0 and 28")
        assertThat(PresetValidation.validateCustomPresetInput(validInput(defaultGstPercent = -1)))
            .containsExactly("GST must be between 0 and 28")
        assertThat(PresetValidation.validateCustomPresetInput(validInput(defaultGstPercent = 0)))
            .isEmpty()
        assertThat(PresetValidation.validateCustomPresetInput(validInput(defaultGstPercent = 28)))
            .isEmpty()
        assertThat(PresetValidation.validateCustomPresetInput(validInput(defaultUnit = " ")))
            .containsExactly("Default unit is required")
    }

    @Test fun `field count messages`() {
        assertThat(PresetValidation.validateCustomPresetInput(validInput(fields = emptyList())))
            .containsExactly("Add at least one field")

        val thirteen = (1..13).map { index ->
            CustomPresetFieldDraft(
                key = "field_" + index,
                label = "Field " + index,
                type = PresetFieldType.TEXT,
            )
        }
        assertThat(PresetValidation.validateCustomPresetInput(validInput(fields = thirteen)))
            .containsExactly("Use at most 12 fields")
    }

    @Test fun `field label and key messages`() {
        fun errorsFor(field: CustomPresetFieldDraft) =
            PresetValidation.validateCustomPresetInput(validInput(fields = listOf(field)))

        assertThat(errorsFor(CustomPresetFieldDraft("power", " ", PresetFieldType.TEXT)))
            .containsExactly("Field label is required")
        assertThat(errorsFor(CustomPresetFieldDraft(" ", "Power", PresetFieldType.TEXT)))
            .containsExactly("Field key is required")
        assertThat(errorsFor(CustomPresetFieldDraft("Max Power", "Power", PresetFieldType.TEXT)))
            .containsExactly("Use lowercase letters, numbers, and underscores")
        assertThat(errorsFor(CustomPresetFieldDraft("brand", "Brand", PresetFieldType.TEXT)))
            .containsExactly("\"brand\" is reserved for an item column")
        assertThat(errorsFor(CustomPresetFieldDraft("model_no", "Model", PresetFieldType.TEXT)))
            .containsExactly("\"model_no\" is reserved for an item column")
    }

    @Test fun `duplicate field keys message`() {
        val fields = listOf(
            CustomPresetFieldDraft("power", "Power", PresetFieldType.TEXT),
            CustomPresetFieldDraft("power", "Power 2", PresetFieldType.NUMBER),
        )

        assertThat(PresetValidation.validateCustomPresetInput(validInput(fields = fields)))
            .containsExactly("Field keys must be unique")
    }

    @Test fun `invalid field type message`() {
        val fields = listOf(CustomPresetFieldDraft("power", "Power", null))

        assertThat(PresetValidation.validateCustomPresetInput(validInput(fields = fields)))
            .containsExactly("Choose text, number, select, or yes/no")
    }

    @Test fun `select option count and blank messages`() {
        fun errorsFor(options: List<String>) = PresetValidation.validateCustomPresetInput(
            validInput(
                fields = listOf(
                    CustomPresetFieldDraft("kind", "Kind", PresetFieldType.SELECT, options = options),
                ),
            ),
        )

        assertThat(errorsFor(listOf("Only"))).containsExactly("Add 2–20 options")
        assertThat(errorsFor((1..21).map { "Option " + it })).containsExactly("Add 2–20 options")
        assertThat(errorsFor(listOf("A", " "))).containsExactly("Options cannot be blank")
        assertThat(errorsFor(listOf("A", "B"))).isEmpty()
    }

    @Test fun `error ordering follows web field order`() {
        val errors = PresetValidation.validateCustomPresetInput(
            validInput(label = "", categoryId = "", defaultGstPercent = null, defaultUnit = "", fields = emptyList()),
        )

        assertThat(errors).containsExactly(
            "Label is required",
            "Category is required",
            "GST must be between 0 and 28",
            "Default unit is required",
            "Add at least one field",
        ).inOrder()
    }

    @Test fun `normalize preset field key canonicalizes like web`() {
        assertThat(PresetValidation.normalizePresetFieldKey("Max Power")).isEqualTo("max_power")
        assertThat(PresetValidation.normalizePresetFieldKey("  Wattage (W) ")).isEqualTo("wattage_w")
        assertThat(PresetValidation.normalizePresetFieldKey("___")).isEqualTo("")
        assertThat(PresetValidation.normalizePresetFieldKey("a".repeat(45) + "!")).isEqualTo("a".repeat(40))
    }
}
