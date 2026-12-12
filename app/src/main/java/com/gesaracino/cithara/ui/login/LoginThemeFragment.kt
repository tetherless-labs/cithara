package com.gesaracino.cithara.ui.login

import android.content.Intent
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.gesaracino.cithara.helper.ThemeChoice
import android.os.Bundle
import androidx.fragment.app.Fragment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentLoginThemeBinding
import com.gesaracino.cithara.helper.ThemeHelper
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.ui.dialog.ColorPickerDialog

private const val ARG_SINGLE_PAGE_MODE = "single_page_mode"

class LoginThemeFragment : Fragment() {
    private var singlePageMode: Boolean = false

    private var _binding: FragmentLoginThemeBinding? = null // memory-leak safe
    private val binding // only valid between onCreateView and onDestroyView.
        get() = _binding!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            singlePageMode = it.getBoolean(ARG_SINGLE_PAGE_MODE)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        _binding = FragmentLoginThemeBinding.inflate(inflater, container, false)

        init()

        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applySavedAccentColorToCard()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null // release from memory
    }

    private fun init() {
        initTrueBlackSwitch()
        initDynamicColorsSwitch()
        setupThemeSelector()
        setupDefaultAccentColorButtons()
        hideColorChoicesBeforeAndroid12()
    }

    /**
     * Dynamic colour needs Android 12, so before it the switch and the swatches change nothing.
     * They are hidden and one line says why. Theme mode and true black work everywhere and stay.
     */
    private fun hideColorChoicesBeforeAndroid12() {
        if (ThemeChoice.supportsColorChoice()) return
        binding.defaultDynamicSwitch.visibility = View.GONE
        binding.colorsDivider.visibility = View.GONE
        binding.chooseAccentColorContainer.visibility = View.GONE
        binding.colorsUnavailableNote.visibility = View.VISIBLE
    }

    private fun initTrueBlackSwitch() {
        if (App.getInstance().preferences.getBoolean("dark_theme_black", false)) {
            binding.trueBlackSwitch.isChecked = true
        }
        binding.trueBlackSwitch.setOnClickListener {
            if (binding.trueBlackSwitch.isChecked) {
                App.getInstance().preferences.edit { putBoolean("dark_theme_black", true) }
            } else {
                App.getInstance().preferences.edit { putBoolean("dark_theme_black", false) }
            }
            ThemeHelper.enableThemeSwitch(activity as AppCompatActivity)
            activity?.recreate()
        }
    }

    private fun initDynamicColorsSwitch() {
        binding.defaultDynamicSwitch.isChecked = Preferences.isDynamicColorAccent()
        binding.defaultDynamicSwitch.setOnClickListener {
            // The stored accent is kept: it is what applies again when dynamic colour is turned off.
            Preferences.setDynamicColorAccent(binding.defaultDynamicSwitch.isChecked)
            updateCurrentColorLabel()
            recreateWithTheme()
        }
    }

    private fun setupThemeSelector() {
        val themeOptions = resources.getStringArray(R.array.theme_list_titles).toList()
        val themeValues  = resources.getStringArray(R.array.theme_list_values)

        val adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_dropdown_item_1line,
            themeOptions
        )

        binding.themesList.apply {
            setAdapter(adapter)
            threshold = 0

            val showAllDropdown = {
                if (adapter.count > 0) {
                    adapter.getFilter().filter(null)
                    showDropDown()
                }
            }

            setOnClickListener {
                showAllDropdown()
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) showAllDropdown()
            }

            val currentIndex = themeValues.indexOf(Preferences.getTheme())
            val initialText = if (currentIndex != -1 && currentIndex < themeOptions.size) {
                themeOptions[currentIndex]
            } else {
                Preferences.getTheme()
            }
            setText(initialText, false)

            setOnItemClickListener { _, _, position, _ ->
                val selectedValue = themeValues[position]
                ThemeHelper.applyTheme(selectedValue)
                Preferences.setTheme(selectedValue)
                ThemeHelper.enableThemeSwitch(activity as AppCompatActivity)
                activity?.recreate()
            }
        }
    }

    private fun setupDefaultAccentColorButtons() {
        binding.cardFlirt.setOnClickListener {

            // We register a "listener" that the dialog can trigger when dismissed
            childFragmentManager.setFragmentResultListener("dialog_result_key", viewLifecycleOwner) { _, bundle ->
                val selectedColor = bundle.getString("color_key")
                if (selectedColor != null) {
                    applyAccentColor(selectedColor)
                }
                setCurrentColorCard(
                    selectedColor
                        ?.removePrefix("HEX:")
                        ?.toColorInt()
                    ?: "#B5076B".toColorInt()
                )
            }

            /*
                We don't actually need to pass this argument,
                I implemented it because we can use it as future reference
                for much more complex behavior.
            */
            val dialog = ColorPickerDialog.newInstance(
                getString(R.string.la_theme_dialog_color_picker_title)
            )
            dialog.show(childFragmentManager, "ColorPickerDialog")
        }
        binding.cardCoral.setOnClickListener {
            applyAccentColor("HEX:#FF5722")
        }
        binding.cardEmerald.setOnClickListener {
            applyAccentColor("HEX:#2E7D32")
        }
        binding.cardEmerald.setOnClickListener {
            applyAccentColor("HEX:#2E7D32")
        }
        binding.cardBlue.setOnClickListener {
            applyAccentColor("HEX:#1976D2")
        }
        binding.cardPurple.setOnClickListener {
            applyAccentColor("HEX:#7B1FA2")
        }
        binding.cardAmber.setOnClickListener {
            applyAccentColor("HEX:#FFA000")
        }
        binding.cardTeal.setOnClickListener {
            applyAccentColor("HEX:#00796B")
        }
        binding.cardSlate.setOnClickListener {
            applyAccentColor("HEX:#455A64")
        }
    }

    private fun applyAccentColor(accent: String) {
        Preferences.setColorAccent(accent)
        // With dynamic colour on, the helper ignores the stored accent, so the tap would do nothing.
        // Choosing a colour means leaving wallpaper colours: turn dynamic off and show it.
        if (ThemeChoice.swatchTurnsDynamicOff(Preferences.isDynamicColorAccent())) {
            Preferences.setDynamicColorAccent(false)
            _binding?.defaultDynamicSwitch?.isChecked = false
        }
        updateCurrentColorLabel()
        recreateWithTheme()
    }

    private fun recreateWithTheme() {
        ThemeHelper.enableThemeSwitch(activity as AppCompatActivity)
        activity?.recreate()
    }

    private fun applySavedAccentColorToCard() {
        val savedColor = Preferences.getColorAccent()
        /*
            Remember, DYNAMIC is the default value.
            Actually, we should deprecate it in favor of
            the method isDynamicColorAccent()

            DYNAMIC is legacy behavior...
            jeez development moves fast

        */
        val colorInt = if (savedColor == "DYNAMIC" || savedColor.isEmpty()) {
            "#B5076B".toColorInt()
        } else {
            val rawHex = savedColor.removePrefix("HEX:")
            if (rawHex.startsWith("#")) {
                rawHex.toColorInt()
            } else {
                "#$rawHex".toColorInt() // May seem redundant but if unchecked the app blows up
            }
        }
        setCurrentColorCard(colorInt)
    }

    /**
     * With dynamic colour on the app uses the wallpaper colours, so this card is not "current": it is
     * the custom colour that applies once dynamic is turned off. Tapping it still opens the picker.
     */
    private fun updateCurrentColorLabel() {
        val views = _binding ?: return
        views.cardFlirtLabel.setText(
            if (Preferences.isDynamicColorAccent()) R.string.settings_theme_source_custom
            else R.string.la_theme_current_colour
        )
    }

    /** The first card shows the colour in use; its label stays readable on any colour. */
    private fun setCurrentColorCard(colorInt: Int) {
        val views = _binding ?: return
        views.cardFlirt.setCardBackgroundColor(colorInt)
        updateCurrentColorLabel()
        views.cardFlirtLabel.setTextColor(
            if (ColorUtils.calculateLuminance(colorInt) > 0.5) Color.BLACK else Color.WHITE
        )
    }

    companion object {
        @JvmStatic
        fun newInstance(singlePageMode: Boolean = false): LoginThemeFragment =
            LoginThemeFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_SINGLE_PAGE_MODE, singlePageMode)
                }
            }
    }
}