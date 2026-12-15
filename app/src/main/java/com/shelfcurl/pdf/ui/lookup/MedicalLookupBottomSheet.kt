package com.shelfcurl.pdf.ui.lookup

import android.app.Dialog
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.shelfcurl.pdf.databinding.ViewMedicalLookupPanelBinding
import com.shelfcurl.pdf.medical.MedicalLookupViewModel
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import kotlinx.coroutines.launch

/**
 * Expandable modal bottom sheet hosting Medora AI & Images-Only Search on phone screens
 * while keeping the PDF reader's page, zoom, and scroll state untouched underneath.
 */
class MedicalLookupBottomSheet : BottomSheetDialogFragment() {

    interface HostCallbacks {
        fun onSaveDefinitionToCurrentNote(def: MedicalDefinition)
        fun getActiveBookId(): String?
        fun getActivePageIndex(): Int
    }

    private var _binding: ViewMedicalLookupPanelBinding? = null
    private val binding get() = _binding!!
    private val viewModel: MedicalLookupViewModel by activityViewModels()
    private var controller: MedicalLookupPanelController? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState) as BottomSheetDialog
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (sheet != null) {
                val behavior = BottomSheetBehavior.from(sheet)
                val availableHeight = requireActivity().window.decorView.height
                    .takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                sheet.layoutParams = sheet.layoutParams.apply { height = (availableHeight * 0.92f).toInt() }
                behavior.peekHeight = (availableHeight * 0.62f).toInt()
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                val ctrl = controller
                if (ctrl != null) {
                    ctrl.handleBackPress {
                        viewModel.closePanel()
                        dismissAllowingStateLoss()
                    }
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = ViewMedicalLookupPanelBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        controller = MedicalLookupPanelController.bind(binding, viewModel, activity as? HostCallbacks) {
            dismissAllowingStateLoss()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    controller?.render(state)
                }
            }
        }
    }

    override fun onCancel(dialog: android.content.DialogInterface) {
        viewModel.closePanel()
        super.onCancel(dialog)
    }

    override fun onDestroyView() {
        controller?.destroy()
        controller = null
        _binding = null
        super.onDestroyView()
    }
}
