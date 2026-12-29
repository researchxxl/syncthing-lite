package net.syncthing.lite.dialogs

import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.syncthing.lite.R
import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.os.Bundle
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import androidx.fragment.app.FragmentManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import net.syncthing.java.core.beans.FileInfo
import net.syncthing.lite.databinding.DialogFileBinding
import net.syncthing.lite.dialogs.downloadfile.DownloadFileDialogFragment
import net.syncthing.lite.dialogs.downloadfile.DownloadFileSpec
import net.syncthing.lite.library.LibraryHandler
import net.syncthing.lite.utils.MimeType
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts

class FileMenuDialogFragment: BottomSheetDialogFragment() {
    companion object {
        private const val ARG_FILE_SPEC = "file spec"
        private const val TAG = "DownloadFileDialog"

        fun newInstance(fileInfo: FileInfo) = newInstance(DownloadFileSpec(
                folder = fileInfo.folder,
                path = fileInfo.path,
                fileName = fileInfo.fileName
        ))

        fun newInstance(fileSpec: DownloadFileSpec) = FileMenuDialogFragment().apply {
            arguments = Bundle().apply {
                putSerializable(ARG_FILE_SPEC, fileSpec)
            }
        }
    }

    private var confirmation: AlertDialog? = null
    private lateinit var saveAsLauncher: ActivityResultLauncher<Intent>

    val fileSpec: DownloadFileSpec by lazy {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            requireArguments().getSerializable(ARG_FILE_SPEC, DownloadFileSpec::class.java)!!
        } else {
            @Suppress("DEPRECATION")
            requireArguments().getSerializable(ARG_FILE_SPEC) as DownloadFileSpec
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        saveAsLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == AppCompatActivity.RESULT_OK) {
                DownloadFileDialogFragment.newInstance(fileSpec, result.data!!.data!!).show(requireActivity().supportFragmentManager)
                dismiss()
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val binding = DialogFileBinding.inflate(inflater, container, false)

        binding.filenameText.text = fileSpec.fileName

        binding.saveAsButton.setOnClickListener {
            saveAsLauncher.launch(
                    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)

                        type = MimeType.getFromFilename(fileSpec.fileName)

                        putExtra(Intent.EXTRA_TITLE, fileSpec.fileName)
                    }
            )
        }

        binding.deleteButton.setOnClickListener {
            if (confirmation != null) return@setOnClickListener
            val context = requireContext()
            confirmation = AlertDialog.Builder(context)
                .setTitle(R.string.dialog_delete_shared_title)
                .setMessage(getString(R.string.dialog_delete_shared_message, fileSpec.folder, fileSpec.path))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.dialog_file_delete) { _, _ ->
                    LibraryHandler(context).syncthingClient { client ->
                        withContext(Dispatchers.Main.immediate) {
                            if (isAdded && view === binding.root) {
                                DeleteFileDialog(context, client, fileSpec.folder, fileSpec.path) {
                                    dismissAllowingStateLoss()
                                }.show()
                            }
                        }
                    }
                }
                .setOnDismissListener { confirmation = null }
                .show()
        }

        return binding.root
    }

    override fun onDestroyView() {
        confirmation?.dismiss()
        confirmation = null
        super.onDestroyView()
    }

    fun show(fragmentManager: FragmentManager) {
        super.show(fragmentManager, TAG)
    }
}
