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
        val reportText = arguments?.getString(ARG_REPORT).orEmpty()
        binding.tvDiagnosticsBody.text = reportText

        binding.btnCopyReport.setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("SwingsLabCameraReport", reportText))
            Toast.makeText(requireContext(), "진단 리포트가 클립보드에 복사되었습니다.", Toast.LENGTH_SHORT).show()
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
