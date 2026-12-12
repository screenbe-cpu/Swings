package com.swings.lab.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.swings.lab.BuildConfig
import com.swings.lab.MainActivity
import com.swings.lab.R
import com.swings.lab.databinding.DialogDiagnosticsBinding

class DiagnosticsBottomSheet : BottomSheetDialogFragment() {

    companion object {
        private const val ARG_REPORT = "arg_report"

        fun newInstance(reportText: String): DiagnosticsBottomSheet {
            return DiagnosticsBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_REPORT, reportText)
                }
            }
        }
    }

    private var _binding: DialogDiagnosticsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogDiagnosticsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val rawReport = arguments?.getString(ARG_REPORT).orEmpty()
        val versionHeader = "앱 버전: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE} / ${BuildConfig.BUILD_COMMIT})"
        val fullReport = "$versionHeader\n\n$rawReport"
        binding.tvDiagnosticsBody.text = fullReport

        binding.btnCheckUpdate.setOnClickListener {
            dismiss()
            (activity as? MainActivity)?.checkForUpdates(manual = true)
        }

        binding.btnCopyReport.setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("SwingsLabCameraReport", fullReport))
            Toast.makeText(requireContext(), getString(R.string.toast_report_copied), Toast.LENGTH_SHORT).show()
        }

        binding.btnCloseDialog.setOnClickListener {
            dismiss()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
