package com.shelfcurl.pdf.ui.lookup

import android.app.Dialog
import android.os.Bundle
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
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import kotlinx.coroutines.launch

/**
 * Expandable modal bottom sheet hosting the Medical Lookup panel on phone screens
 * while keeping the PDF reader's page, zoom, and scroll state untouched underneath.
 */
class MedicalLookupBottomSheet : BottomSheetDialogFragment() {

    interface HostCallbacks {
        fun onSaveDefinitionToCurrentNote(def: MedicalDefinition)
        fun onSaveArticleFromLookup(article: MedicalArticleItem)
        fun onOpenImageGallery(images: List<MedicalImageItem>, index: Int)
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
                behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.62f).toInt()
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                sheet.layoutParams.height = (resources.displayMetrics.heightPixels * 0.86f).toInt()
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
        val host = activity as? HostCallbacks
        controller = MedicalLookupPanelController(
            binding = binding,
            context = requireContext(),
            onSearchRequested = { q, refresh ->
                viewModel.lookup(
                    rawQuery = q,
                    bookId = host?.getActiveBookId(),
                    pageIndex = host?.getActivePageIndex(),
                    forceRefresh = refresh
                )
            },
            onTabSelected = { viewModel.selectTab(it) },
            onModeSelected = viewModel::changeImageSearchMode,
            onLoadMore = viewModel::loadMoreImages,
            onCategorySelected = { viewModel.selectImageCategory(it) },
            onSortSelected = { viewModel.setResearchSortOrder(it) },
            onBookmarkTerm = {
                viewModel.toggleSaveCurrentTerm(host?.getActiveBookId(), host?.getActivePageIndex())
            },
            onSaveDefinitionToNote = { host?.onSaveDefinitionToCurrentNote(it) },
            onSaveArticle = { host?.onSaveArticleFromLookup(it) },
            onImageClicked = { imgs, idx -> host?.onOpenImageGallery(imgs, idx) },
            onClose = {
                viewModel.closePanel()
                dismissAllowingStateLoss()
            }
        )

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    controller?.render(state)
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        controller = null
        _binding = null
    }
}
