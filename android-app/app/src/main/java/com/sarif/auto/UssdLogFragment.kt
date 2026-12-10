package com.sarif.auto

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.sarif.auto.databinding.FragmentUssdLogBinding

class UssdLogFragment : Fragment() {

    private var _binding: FragmentUssdLogBinding? = null
    private val binding get() = _binding!!

    private val adapter = ServedRequestsAdapter()
    private val logStore by lazy { UssdLogStore(requireContext()) }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentUssdLogBinding.inflate(inflater, container, false)
        return PullToRefresh.wrap(binding.root) { refreshList() }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        HeaderChrome.attach(this, view)
        binding.recyclerServed.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerServed.adapter = adapter
        binding.editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = refreshList()
        })
        refreshList()
    }

    override fun onResume() {
        super.onResume()
        HeaderChrome.refresh(view)
        refreshList()
    }

    fun refreshList() {
        if (_binding == null) return
        val all = logStore.loadRecent()
        val query = binding.editSearch.text?.toString().orEmpty().trim()
        adapter.setItems(if (query.isEmpty()) all else ActivitySearch.filter(requireContext(), all, query))
        val n = adapter.itemCount
        binding.textEmpty.text = if (query.isNotEmpty() && all.isNotEmpty()) {
            getString(R.string.activity_search_no_results, query)
        } else {
            getString(R.string.ussd_log_empty)
        }
        binding.textEmpty.visibility = if (n == 0) View.VISIBLE else View.GONE
        binding.recyclerServed.visibility = if (n == 0) View.GONE else View.VISIBLE
        if (n > 0) {
            binding.recyclerServed.scrollToPosition(n - 1)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
